package prism.explorer

import prime.settings.kept
import prism.preferences.Preferences
import prism.preferences.QuickAccess

/*
 * How a window of settings writes the preferences: nothing until the user applies, and then only what they changed,
 * over the preferences as they are by then, so that what was changed meanwhile elsewhere (quick access arranged from a
 * window, a window zoomed) is kept unless it was changed here too. Every window of settings writes by this, whatever
 * of the preferences it sets.
 */

/**
 * [current], with each part of these that is not as it was in [base]: what a window that opened on [base], and made
 * these of it, writes over the preferences as they are by then. Every part is said here once (writtentest.kt holds
 * that none is left out); two are not all or nothing:
 *
 * The other windows' sizes are each window's own, as Ctrl and the wheel leave them, and never a window of settings'.
 * And of quick access a window of settings changes the keys alone, which are written onto quick access as it now
 * is, whatever else changed in it meanwhile.
 */
fun Preferences.over(base: Preferences, current: Preferences): Preferences {
	val edited = this

	fun <T> kept(part: (Preferences) -> T): T = kept(part(base), part(edited), part(current))

	val was = base.quickAccess ?: QuickAccess.DEFAULT
	val quick = quickAccess ?: QuickAccess.DEFAULT

	return current
		.copy(
			pinned = kept(Preferences::pinned),
			bindings = kept(Preferences::bindings),
			pickerKeys = kept(Preferences::pickerKeys),
			pickerBindings = kept(Preferences::pickerBindings),
			terminal = kept(Preferences::terminal),
			actions = kept(Preferences::actions),
			places = kept(Preferences::places),
			textSearches = kept(Preferences::textSearches),
			editor = kept(Preferences::editor),
			disabled = kept(Preferences::disabled),
			menu = kept(Preferences::menu),
			listings = kept(Preferences::listings),
			typography = kept(Preferences::typography),
			rows = kept(Preferences::rows),
			scales =
				current.scales.copy(
					explorer = kept { it.scales.explorer },
					picker = kept { it.scales.picker },
					sidebar = kept { it.scales.sidebar },
				),
			dates = kept(Preferences::dates),
			theme = kept(Preferences::theme),
			themes = kept(Preferences::themes),
			sidebarCollapse = kept(Preferences::sidebarCollapse),
			compactActions = kept(Preferences::compactActions),
			clipMarks = kept(Preferences::clipMarks),
			titlebar = kept(Preferences::titlebar),
			scrolling = kept(Preferences::scrolling),
			scrollSpeed = kept(Preferences::scrollSpeed),
			jumpPause = kept(Preferences::jumpPause),
			launcher = kept(Preferences::launcher),
			aliases = kept(Preferences::aliases),
			recentsCollapsed = kept(Preferences::recentsCollapsed),
			recentsView = kept(Preferences::recentsView),
			linux = kept(Preferences::linux),
			thumbnails = kept(Preferences::thumbnails),
			recentsHidden = kept(Preferences::recentsHidden),
			sidebarShown = kept(Preferences::sidebarShown),
			sidebarFolded = kept(Preferences::sidebarFolded),
			drives = kept(Preferences::drives),
			excluding = kept(Preferences::excluding),
			indexing = kept(Preferences::indexing),
			thumbnailing = kept(Preferences::thumbnailing),
		).let { over ->
			if (quick != was)
				over.arranging(
					(current.quickAccess ?: QuickAccess.DEFAULT).keyedAs(quick, since = was),
				)
			else
				over
		}
}
