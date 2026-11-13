package com.urbanairship.devapp.home

import androidx.navigation3.runtime.NavEntry
import com.urbanairship.devapp.Destination
import com.urbanairship.devapp.embedded.EmbeddedAiScreen
import com.urbanairship.devapp.thomas.LayoutsHomeScreen
import com.urbanairship.devapp.tv.TvEmbeddedScrollScreen

data object QuickAccess {
    fun restore(value: String): Destination? {
        return when(value) {
            NamedUserScreen.NAME-> NamedUserScreen
            ThomasLayoutsHome.NAME -> ThomasLayoutsHome
            EmbeddedAi.NAME -> EmbeddedAi
            TvEmbeddedScroll.NAME -> TvEmbeddedScroll
            else -> null
        }
    }

    data object TvEmbeddedScroll: Destination {
        const val NAME = "tv_embedded_scroll"

        override fun serialize(): String = NAME

        override fun navigationEntry(
            onNavigate: (Destination) -> Unit,
            onPopBackStack: () -> Unit
        ): NavEntry<Any> {
            return NavEntry(this) {
                TvEmbeddedScrollScreen()
            }
        }
    }

    data object EmbeddedAi: Destination {
        const val NAME = "embedded_ai"

        override fun serialize(): String = NAME

        override fun navigationEntry(
            onNavigate: (Destination) -> Unit,
            onPopBackStack: () -> Unit
        ): NavEntry<Any> {
            return NavEntry(this) {
                EmbeddedAiScreen(
                    onNavigateUp = onPopBackStack
                )
            }
        }
    }

    data object NamedUserScreen: Destination {
        const val NAME = "named_user"

        override fun serialize(): String = NAME

        override fun navigationEntry(
            onNavigate: (Destination) -> Unit,
            onPopBackStack: () -> Unit
        ): NavEntry<Any> {
            return NavEntry(this) {
                NamedUserScreen(
                    onNavigateUp = onPopBackStack
                )
            }
        }
    }

    data object ThomasLayoutsHome: Destination {
        const val NAME = "thomas_layouts"

        override fun serialize(): String = NAME

        override fun navigationEntry(
            onNavigate: (Destination) -> Unit,
            onPopBackStack: () -> Unit
        ): NavEntry<Any> {
            return NavEntry(this) {
                LayoutsHomeScreen(
                    onNavigate = onNavigate,
                    onNavigateUp = onPopBackStack
                )
            }
        }
    }
}
