/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.ui

import com.urbanairship.android.layout.util.ResourceUtils
import com.urbanairship.android.layout.environment.EnvironmentFrame
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.annotation.RestrictTo
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat.setDecorFitsSystemWindows
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.urbanairship.UALog
import com.urbanairship.android.layout.ai.DefaultThomasAIInference
import com.urbanairship.android.layout.ModalPresentation
import com.urbanairship.android.layout.ModelFactoryException
import com.urbanairship.android.layout.ThomasListenerInterface
import com.urbanairship.android.layout.display.DisplayArgsLoader
import com.urbanairship.android.layout.display.DisplayArgsLoader.LoadException
import com.urbanairship.android.layout.environment.DefaultViewEnvironment
import com.urbanairship.android.layout.environment.ExternalReporter
import com.urbanairship.android.layout.environment.LayoutEvent
import com.urbanairship.android.layout.environment.ModelEnvironment
import com.urbanairship.android.layout.environment.Reporter
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.event.ReportingEvent
import com.urbanairship.android.layout.property.ModalPlacement
import com.urbanairship.android.layout.reporting.DisplayTimer
import com.urbanairship.android.layout.reporting.LayoutData
import com.urbanairship.android.layout.view.ModalView
import com.urbanairship.android.layout.view.dispatchScenePagerKey
import com.urbanairship.android.layout.widget.TouchAwareAirshipWebView
import com.urbanairship.util.parcelableExtra
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.launch

/**
 * @hide
 */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
public class ModalActivity : AppCompatActivity() {

    private val viewModel by lazy {
        ViewModelProvider(this)[LayoutViewModel::class.java]
    }

    private val isAtLeastApi35 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM
    private val isAtLeastApi28 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P

    private lateinit var loader: DisplayArgsLoader
    private lateinit var externalListener: ThomasListenerInterface
    private lateinit var reporter: Reporter
    private lateinit var displayTimer: DisplayTimer
    private lateinit var modelEnvironment: ModelEnvironment
    private lateinit var presentation: ModalPresentation
    private lateinit var placement: ModalPlacement

    private var disableBackButton = false
    private var dismissReported = false
    private var modalView: ModalView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        // Always enable edge-to-edge for this Activity.
        // If the displayed layout does not ignore safe areas,
        // we'll inset it to only draw in the safe area.
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        loader = parcelableExtra(EXTRA_DISPLAY_ARGS_LOADER) ?: run {
            UALog.e("Missing layout args loader")
            finish()
            return@onCreate
        }

        // Bundle stores whole milliseconds; the timer itself works in Duration.
        val restoredTime = (savedInstanceState?.getLong(KEY_DISPLAY_TIME) ?: 0).milliseconds
        displayTimer = DisplayTimer(this, restoredTime)

        try {
            val args = loader.getDisplayArgs()
            externalListener = args.listener
            reporter = ExternalReporter(externalListener)

            presentation = (args.payload.presentation as? ModalPresentation) ?: run {
                UALog.e("Not a modal presentation")
                finish()
                return@onCreate
            }

            disableBackButton = presentation.disableBackButton

            onBackPressedDispatcher.addCallback(this) {
                if (moveFocusOutOfWebView()) return@addCallback

                if (!disableBackButton) {
                    reportDismissFromOutside()
                    finishAfterTransition()
                }
            }

            modelEnvironment = viewModel.getOrCreateEnvironment(
                reporter = reporter,
                actionRunner = args.actionRunner,
                displayTimer = displayTimer,
                aiInference = DefaultThomasAIInference.create(args.ai),
                shuffleSeed = args.randomSeed,
                environmentConditions = args.payload.environmentConditions,
                selectsOnEnvironmentConditions = args.payload.selectsOnEnvironmentConditions,
                namedColors = args.payload.namedColors
            )

            // Seeded here rather than by the view, with the frame the view will fill, so the
            // placement the window is built around is chosen with the conditions it will see.
            modelEnvironment.seedEnvironment(window.decorView, modalFrame())
            placement = presentation.getResolvedPlacement(this, modelEnvironment.environmentConditionValues)

            handleEdgeToEdge(drawsEdgeToEdge(placement))

            val model = viewModel.getOrCreateModel(args.payload.view, modelEnvironment)

            observeLayoutEvents(modelEnvironment.layoutEvents)
            modelEnvironment.stateScopes.reportTo(externalListener, lifecycleScope)

            val viewEnvironment: ViewEnvironment = DefaultViewEnvironment(
                this,
                args.inAppActivityMonitor,
                args.webViewClientFactory,
                args.imageCache,
                placement.extendsUnderAnyEdge(),
                args.payload.version,
                receivesKeysWithoutFocus = true
            )

            val view = ModalView(this, model, presentation, viewEnvironment).apply {
                id = viewModel.rootViewId
                layoutParams = ConstraintLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
                // The placement is built into the window and views, so another one recreates.
                onPlacementSuperseded = { recreate() }

                if (presentation.dismissOnTouchOutside) {
                    setOnClickOutsideListener {
                        reportDismissFromOutside()
                        finishAfterTransition()
                    }
                }
            }

            setContentView(view)
            modalView = view

            placement.transition?.let {
                window.enterTransition  = TransitionFactory.modalTransition(it.enter, view.frameView, view.shadeView)
                window.returnTransition = TransitionFactory.modalTransition(it.exit, view.frameView, view.shadeView)
            }

            ViewCompat.setOnApplyWindowInsetsListener(view) { _, windowInsets ->
                view.applySafeArea(windowInsets, fitsDecor = !drawsEdgeToEdge(placement) && !isAtLeastApi28)
            }

            ViewCompat.requestApplyInsets(view)
        } catch (e: LoadException) {
            UALog.e(e, "Failed to load model!")
            finish()
        } catch (e: ModelFactoryException) {
            UALog.e(e, "Failed to load model!")
            finish()
        }
    }

    /**
     * Steps D-pad or keyboard focus out of a web page and onto the next view in the scene, so
     * Back leaves the page before it leaves the scene.
     *
     * @return `true` if focus moved.
     */
    private fun moveFocusOutOfWebView(): Boolean {
        val webView = currentFocus as? TouchAwareAirshipWebView ?: return false
        if (webView.isInTouchMode) return false

        val target = webView.focusSearch(View.FOCUS_FORWARD)?.takeIf { it !== webView } ?: return false
        return target.requestFocus(View.FOCUS_FORWARD)
    }

    /** Override to optionally disable the back button. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        // If the back button is pressed, and it's disabled, we ignore it.
        if (keyCode == KeyEvent.KEYCODE_BACK && disableBackButton) {
            if (event?.repeatCount == 0 && moveFocusOutOfWebView()) return true
            UALog.v("Ignored back button press. Back button is disabled for this Scene.")
            return true
        }
        if (event != null && pageFromUnfocusedKey(event)) return true
        // Otherwise, let the event through.
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (event != null && pageFromUnfocusedKey(event)) return true
        return super.onKeyUp(keyCode, event)
    }

    // With focus in the scene, ModalView's own dispatch has already offered the key to the pager.
    private fun pageFromUnfocusedKey(event: KeyEvent): Boolean =
        currentFocus == null && modalView?.dispatchScenePagerKey(event) == true

    /**
     * Keeps the activity through a resize or rotation, unless the new configuration selects a
     * different placement; the placement is built into the window and views, so that recreates.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!::placement.isInitialized) return
        if (presentation.getResolvedPlacement(this, modelEnvironment.environmentConditionValues) !== placement) {
            recreate()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing && ::loader.isInitialized) {
            loader.dispose()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong(KEY_DISPLAY_TIME, displayTimer.time.inWholeMilliseconds)
    }

    private fun observeLayoutEvents(events: Flow<LayoutEvent>) = lifecycleScope.launch {
        events
            .filterIsInstance<LayoutEvent.Finish>()
            .collect { finishAfterTransition() }
    }

    private fun reportDismissFromOutside(state: LayoutData = LayoutData.EMPTY) {
        if (dismissReported) {
            UALog.e { "Dismissed already called! not reporting dismiss again." }
            return
        }

        reporter.report(
            event = ReportingEvent.Dismiss(
                data = ReportingEvent.DismissData.UserDismissed,
                displayTime = displayTimer.time,
                context = state
            )
        )
        dismissReported = true
    }

    /**
     * Returns the frame the modal view will be laid out at: the whole window, which it fills edge to
     * edge, or below API 28, where the platform keeps the content inside the system bars, the safe
     * window.
     */
    private fun modalFrame(): EnvironmentFrame {
        val window = ResourceUtils.getWindowPixels(this, this.window.decorView)
        return if (isAtLeastApi28) {
            EnvironmentFrame(window.width, window.height)
        } else {
            EnvironmentFrame(window.safeWidth, window.safeHeight)
        }
    }

    /**
     * Returns whether the window must reach under the system bars: the frame is sized in the window, or an edge extends.
     *
     * @param placement the modal placement shown.
     * @return true when the window should draw edge-to-edge.
     */
    private fun drawsEdgeToEdge(placement: ModalPlacement): Boolean =
        placement.safeArea.isWindow || placement.extendsUnderAnyEdge()

    private fun handleEdgeToEdge(drawsEdgeToEdge: Boolean) {
        when {
            // On API 34 or below the system bars are opaque unless made transparent.
            drawsEdgeToEdge && !isAtLeastApi35 -> transparentSystemBars()
            // AppCompat decor on API 27 and below doesn't truly go edge-to-edge with a translucent
            // window. We'll let the platform keep us in the safe area.
            !drawsEdgeToEdge && !isAtLeastApi28 -> setDecorFitsSystemWindows(window, true)
        }
    }

    @Suppress("DEPRECATION")
    private fun transparentSystemBars() {
        // These are both deprecated and do nothing on API 35+,
        // but we still want to set them for older API levels.
        window.statusBarColor = Color.TRANSPARENT
        // Below API 29 nothing draws behind the navigation bar but the frame of a window-sized
        // placement, so a transparent one is black under enableEdgeToEdge's dark icons; keep its scrim.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q || placement.safeArea.isWindow) {
            window.navigationBarColor = Color.TRANSPARENT
        }
    }

    public companion object {
        // Asset loader
        public const val EXTRA_DISPLAY_ARGS_LOADER: String =
            "com.urbanairship.android.layout.ui.EXTRA_DISPLAY_ARGS_LOADER"

        private const val KEY_DISPLAY_TIME = "display_time"
    }
}
