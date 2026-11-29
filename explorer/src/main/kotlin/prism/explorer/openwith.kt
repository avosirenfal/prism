package prism.explorer

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import prism.browser.Act
import prism.browser.ButtonRow
import prism.browser.Card
import prism.browser.CheckBox
import prism.browser.Field
import prism.browser.Glyph
import prism.browser.LazyScrollArea
import prism.browser.ListHeading
import prism.browser.ListRow
import prism.browser.LocalPalette
import prism.browser.LocalType
import prism.browser.Space
import prism.browser.rememberChanger
import prism.desktop.Application
import prism.desktop.Applications
import prism.desktop.FileTypes
import prism.desktop.Launched
import prism.desktop.MimeType
import prism.platform.Os
import prism.preferences.LinuxPreferences
import prism.preferences.preferences

/*
 * Choosing an application: to open files with ("Open with…"), or to make the one that opens a type (the properties'
 * "Change…"). The applications the files' types say they open come first, then every other, by name; typing narrows
 * both. Opening files, the one chosen can be made the default for their type as well, as every desktop's chooser offers.
 */

/** A heading over the applications under it. */
data class Section(
	val heading: String,
	val applications: PersistentList<Application>,
)

/**
 * The applications offered for [choice]: those [recommended] for what is chosen for, and the [others]. What [filter]
 * leaves of them is shown, and [chosen] is one of those, or none where it leaves nothing; [always] is whether the one
 * chosen is to become the default too, which only files of one type can be given. [newWindow] is whether the files
 * open in a new window of the application's, where that is asked (files opened, on Linux), and none where it is not.
 */
data class Chooser(
	val choice: Choice,
	val recommended: PersistentList<Application>,
	val others: PersistentList<Application>,
	val filter: String = "",
	val chosen: Application? = recommended.firstOrNull() ?: others.firstOrNull(),
	val always: Boolean = false,
	val newWindow: Boolean? = null,
) {
	/** The sections the filter leaves, each with something in it. */
	val sections: List<Section> =
		listOf(Section("Recommended", recommended), Section("Other applications", others))
			.map { section ->
				section.copy(
					applications =
						section.applications
							.filter {
								it.matches(filter)
							}.toPersistentList(),
				)
			}.filter { it.applications.isNotEmpty() }

	/** Every application shown, in order. */
	val shown: List<Application> = sections.flatMap { it.applications }

	/** The type the one chosen can be made the default for, where it can be. */
	val defaultable: MimeType? =
		when (choice) {
			is Choice.Open -> choice.type
			is Choice.Default -> null
		}

	/** These, narrowed to [text]: what is chosen stays chosen while it is shown, and the first shown is chosen if not. */
	fun filtered(text: String): Chooser {
		val narrowed = copy(filter = text)

		return narrowed.copy(
			chosen =
				chosen?.takeIf { it in narrowed.shown } ?: narrowed.shown.firstOrNull(),
		)
	}

	/** These, with the application [by] rows below the one chosen (above, for a negative [by]) chosen, at either end. */
	fun moved(by: Int): Chooser {
		val at = shown.indexOf(chosen)

		return copy(chosen = shown.getOrNull((at + by).coerceIn(0, shown.lastIndex)) ?: chosen)
	}

	private fun Application.matches(text: String): Boolean =
		text.isBlank() || name.contains(text.trim(), ignoreCase = true) ||
			id.contains(text.trim(), ignoreCase = true)
}

/**
 * The chooser for [choice]: the applications that open every type it is for recommended, and the rest after them.
 * Files opened where [linux] is asked (on Linux) open in a new window as it says of the first one's type.
 */
fun chooserOf(
	choice: Choice,
	applications: Applications,
	types: FileTypes,
	linux: LinuxPreferences? = null,
): Chooser {
	val forTypes =
		when (choice) {
			is Choice.Open -> choice.paths.map(types::of).distinct()
			is Choice.Default -> listOf(choice.type)
		}

	val recommended =
		forTypes
			.map(applications::forType)
			.reduceOrNull { both, next -> both.filter { it in next } }
			.orEmpty()

	val newWindow =
		(choice as? Choice.Open)?.paths?.firstOrNull()?.let { first ->
			linux?.newInstanceFor(types.lineage(types.of(first)).map { it.name })
		}

	return Chooser(
		choice,
		recommended.toPersistentList(),
		applications.all().filterNot { it in recommended }.toPersistentList(),
		newWindow = newWindow,
	)
}

/** The heading over the applications: what they are chosen for. */
fun headingOf(choice: Choice, types: FileTypes): String =
	when (choice) {
		is Choice.Open ->
			choice.paths.singleOrNull()?.let { "Open “${it.fileName}” with:" }
				?: "Open ${choice.paths.size} files with:"
		is Choice.Default -> "Default application for ${describedType(choice.type, types)}:"
	}

/**
 * The chooser for [choice] on [explorer]'s desktop: confirmed, the files are opened with the application chosen (made
 * their type's default as well, where that was asked), or it is made the type's default; closed then, or left open to
 * say why it could not be.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun OpenWithView(choice: Choice, explorer: Explorer, onClose: () -> Unit) {
	val desktop = explorer.desktop
	val palette = LocalPalette.current
	val type = LocalType.current
	val scope = rememberCoroutineScope()

	val loaded by produceState<Chooser?>(null, choice) {
		value =
			withContext(Dispatchers.IO) {
				chooserOf(
					choice,
					desktop.applications,
					desktop.types,
					explorer.preferences.preferences.value.linux
						.takeIf { Os.current == Os.Linux },
				)
			}
	}

	var edited by remember { mutableStateOf<Chooser?>(null) }
	var failure by remember { mutableStateOf<String?>(null) }
	val filter = remember { FocusRequester() }
	val chooser = edited ?: loaded ?: return Message("Loading applications…")
	// What the window's rows and fields change the chooser by, made to it as it is then: the rows are not composed
	// again for every move of the arrows, or letter typed, that leaves them as they were.
	val change = rememberChanger(chooser) { edited = it }
	// What confirming opens with: the chooser as it is when it is confirmed. A Changer changes a value, and does not
	// say what it is, so what is to be done with the value itself reads it here.
	val now by rememberUpdatedState(chooser)

	/** The application [chooser] has chosen opened with, as it says: by default, the chooser as it is now. */
	fun confirm(chooser: Chooser = now) {
		val application = chooser.chosen ?: return

		scope.launch {
			failure =
				withContext(Dispatchers.IO) {
					try {
						confirmed(chooser, application, explorer)
					} catch (failed: IOException) {
						"Couldn't save the default: ${failed.message}"
					}
				}
			if (failure == null)
				onClose()
		}
	}

	LaunchedEffect(Unit) { filter.requestFocus() }

	Column(Modifier.fillMaxSize()) {
		Column(
			Modifier
				.weight(
					1f,
				).fillMaxWidth()
				.padding(
					start = Space.xl,
					end = Space.xl,
					top = Space.l,
					bottom = Space.l,
				),
			verticalArrangement = Arrangement.spacedBy(Space.m),
		) {
			Text(headingOf(choice, desktop.types), style = type.title)
			Field(
				chooser.filter,
				{ typed -> change { it.filtered(typed) } },
				Modifier.fillMaxWidth(),
				hint = "Search applications",
				leading = Glyph.Search,
				focus = filter,
				onKey = {
					when {
						it.type != KeyEventType.KeyDown -> false
						it.key == Key.DirectionDown -> true.also { change { it.moved(1) } }
						it.key == Key.DirectionUp -> true.also { change { it.moved(-1) } }
						it.key == Key.Enter || it.key == Key.NumPadEnter -> true.also { confirm() }
						else -> false
					}
				},
			)
			Card(Modifier.weight(1f)) {
				LazyScrollArea(Modifier.fillMaxSize(), padding = PaddingValues(Space.xs)) {
					chooser.sections.forEach { section ->
						item(key = section.heading) { ListHeading(section.heading) }
						items(section.applications, key = { section.heading + it.id }) { application ->
							ListRow(
								application.name,
								chosen = application == chooser.chosen,
								trailing = {
									Text(
										application.id.removeSuffix(".desktop"),
										style = type.muted,
										maxLines = 1,
										overflow = TextOverflow.Ellipsis,
										modifier = Modifier.widthIn(max = 220.dp),
									)
								},
								onDoubleClick = {
									val picked = now.copy(chosen = application)

									edited = picked
									confirm(picked)
								},
							) { change { it.copy(chosen = application) } }
						}
					}
					if (chooser.shown.isEmpty())
						item { ListHeading("No matching applications") }
				}
			}
			chooser.defaultable?.let {
				CheckBox(
					"Always use for ${describedType(it, desktop.types)}",
					chooser.always,
				) { always ->
					change { it.copy(always = always) }
				}
			}
			chooser.newWindow?.let { newWindow ->
				CheckBox("Open in a new window", newWindow) { window ->
					change {
						it.copy(newWindow = window)
					}
				}
				// Where the application chosen has no way to be asked for one, said: it opens as it always does.
				chooser.chosen
					?.takeIf { newWindow && !desktop.launcher.opensNewWindows(it) }
					?.let {
						Text(
							"${it.name} can't be asked for a new window, and opens in the one it has.",
							style = type.muted,
						)
					}
			}
			failure?.let { Text(it, style = type.body.copy(color = palette.dangerText)) }
		}
		DialogFoot {
			ButtonRow(
				Act(
					when (choice) {
						is Choice.Open -> "Open"
						is Choice.Default -> "Set as default"
					},
					"open",
					chooser.chosen != null,
				) { confirm() },
				secondary = listOf(Act("Cancel", "cancel", onClick = onClose)).toPersistentList(),
			)
		}
	}
}

/** What confirming [chooser] with [application] did: nothing went wrong, or why it did. */
private fun confirmed(
	chooser: Chooser,
	application: Application,
	explorer: Explorer,
): String? =
	when (val choice = chooser.choice) {
		is Choice.Default -> null.also { explorer.setDefault(choice.type, application) }
		is Choice.Open -> {
			chooser.defaultable
				?.takeIf {
					chooser.always
				}?.let { explorer.setDefault(it, application) }
			// Whether files of the type open in a new window is kept for the type, where it was changed here.
			chooser.newWindow?.let { newWindow ->
				chooser.defaultable?.let { type ->
					val lineage =
						explorer.desktop.types
							.lineage(type)
							.map { it.name }

					if (explorer.preferences.preferences.value.linux
							.newInstanceFor(lineage) !=
						newWindow
					)
						explorer.preferences.update {
							copy(
								linux = linux.newInstanceOf(lineage, newWindow),
							)
						}
				}
			}

			when (
				val launched =
					explorer.desktop.launcher.launch(
						application,
						choice.paths,
						explorer.preferences.preferences.value.terminal,
						newWindow = chooser.newWindow == true,
					)
			) {
				is Launched.Started -> null
				is Launched.Failed -> "Couldn't start ${launched.what}. ${launched.why}"
			}
		}
	}

/** The window's title for [choice]. */
fun openWithTitleOf(choice: Choice): String =
	when (choice) {
		is Choice.Open -> "Open with"
		is Choice.Default -> "Default application"
	}
