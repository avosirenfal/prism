package prism.browser

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.delay
import prime.ui.Act
import prime.ui.ButtonRow
import prime.ui.CheckBox
import prime.ui.Emphasis
import prime.ui.Field
import prime.ui.Glyph
import prime.ui.GlyphIcon
import prime.ui.Labelled
import prime.ui.LocalPalette
import prime.ui.LocalType
import prime.ui.Modal
import prime.ui.ModalWidth
import prime.ui.ProgressBar
import prime.ui.PushButton
import prime.ui.Segmented
import prime.ui.Select
import prime.ui.Space
import prime.ui.Spinner
import prism.desktop.DriveAct
import prism.desktop.Drives
import prism.desktop.FileSystem
import prism.desktop.FormatChoice
import prism.desktop.FormatPlan
import prism.desktop.Offer
import prism.desktop.Pressing
import prism.desktop.Removal
import prism.desktop.Scheme
import prism.desktop.Volume
import prism.desktop.Working
import prism.desktop.renames

/*
 * The windows that ask about a volume before anything is done to it: how a device is to be formatted, what a volume is
 * to be called, what unlocks one. Each holds what is typed in it and no more; what it asks for goes to the volume
 * service ([BrowserEvent.Drive]), and it stays open, waiting, until that says how it ended: closed where it was done,
 * and saying why where it was not, to be answered again.
 *
 * None of them can ask for what cannot be: the button that starts is off until what is typed is something the file
 * system holds, and a file system this machine cannot make is listed with what it would need and cannot be chosen.
 */

/** How the device [volume] is on is formatted, unless the user says otherwise: as a stick of its size usually is. */
internal fun planFor(volume: Volume, formats: List<FormatChoice>): FormatPlan {
	val size = volume.device?.size ?: volume.size ?: 0L
	val can = formats.filter { it.missing == null }.map { it.fileSystem }

	// What everything reads, where the device is small enough for it; else what holds large files and is read widely.
	val fileSystem =
		listOf(
			if (size <=
				FAT32_MOST
			)
				FileSystem.Fat32
			else
				FileSystem.ExFat,
			FileSystem.ExFat,
			FileSystem.Fat32,
		).firstOrNull { it in can }
			?: can.firstOrNull()
			?: FileSystem.Fat32

	return FormatPlan(
		if (size > MBR_MOST) Scheme.Gpt else Scheme.Mbr,
		fileSystem,
		volume.label
			.takeIf {
				volume.state is Volume.State.Mounted || volume.state == Volume.State.Unmounted
			}?.takeIf {
				fileSystem.refusal(it) == null
			}.orEmpty(),
	)
}

/** The largest device FAT32 is made on by the tools that make it, as Windows has it: 32 GiB. */
private const val FAT32_MOST = 32L * 1024 * 1024 * 1024

/** The largest device an MBR's 32-bit sector counts reach: 2 TiB. */
private const val MBR_MOST = 2L * 1024 * 1024 * 1024 * 1024

/** The window [driving] is, over the browser, for its volume as [drives] now has it. */
@Composable
internal fun DriveLayer(
	driving: Driving,
	drives: Drives,
	onEvent: (BrowserEvent) -> Unit,
) {
	val volume = drives.volume(driving.volume) ?: driving.of

	when (driving.asking) {
		Offer.Format -> FormatLayer(driving, volume, drives.formats, onEvent)
		Offer.Rename -> RenameLayer(driving, volume, onEvent)
		Offer.Unlock -> UnlockLayer(driving, volume, onEvent)
		// Asked of the volume outright, with nothing to ask the user first.
		Offer.Mount, Offer.Unmount, Offer.Remove, Offer.Lock, Offer.TakeOwnership -> Unit
	}
}

/** What went wrong the last time, where something did. */
@Composable
private fun Failure(driving: Driving) {
	driving.failed?.let {
		Text(
			it,
			style = LocalType.current.body.copy(color = LocalPalette.current.dangerText),
			modifier = Modifier.testTag("drive-failed"),
		)
	}
}

/** The spinner a window shows beside its title while what it asked is under way. */
private fun waiting(driving: Driving): (@Composable () -> Unit)? =
	driving.running
		.takeIf {
			it
		}?.let { { Spinner(LocalPalette.current.accentText, LocalType.current.icon) } }

/**
 * The window that formats a device: what it is, how it is laid out, the file system, the label, and whether it is
 * zeroed first; then one button that erases it. While it formats, how far along it is, and nothing to press.
 */
@Composable
private fun FormatLayer(
	driving: Driving,
	volume: Volume,
	formats: PersistentList<FormatChoice>,
	onEvent: (BrowserEvent) -> Unit,
) {
	val palette = LocalPalette.current
	val type = LocalType.current
	var plan by remember(driving.volume) { mutableStateOf(planFor(driving.of, formats)) }
	val refusal = plan.fileSystem.refusal(plan.label)
	val missing = formats.firstOrNull { it.fileSystem == plan.fileSystem }?.missing
	val device = volume.device
	val name = device?.name ?: volume.label

	fun close() {
		// Not while it formats: there is no stopping a file system half made, and nothing to go back to.
		if (!driving.running)
			onEvent(BrowserEvent.AskingDrive(null))
	}

	Modal(
		"Format $name",
		onDismiss = ::close,
		width = ModalWidth.Medium,
		outside = false,
		tag = "format",
		leading = waiting(driving),
		buttons = {
			ButtonRow(
				Act(
					"Format",
					"format-start",
					enabled =
						!driving.running && refusal == null && missing == null,
				) {
					onEvent(BrowserEvent.Drive(DriveAct.Format(driving.volume, plan)))
				},
				secondary =
					listOf(
						Act("Cancel", "format-cancel", enabled = !driving.running, onClick = ::close),
					).toPersistentList(),
				danger = true,
			)
		},
	) {
		Labelled("Device") {
			Text(
				listOfNotNull(
					name,
					device?.size?.let(::sizeOf),
					device?.bus?.name?.uppercase(),
				).joinToString(" · "),
				style = type.strong,
				modifier = Modifier.testTag("format-device"),
			)
			if (volume.state != Volume.State.Blank)
				Text(
					"Now: " +
						(
							(volume.state as? Volume.State.Foreign)?.holds
								?: (
									volume.label +
										(FileSystem.of(volume.fileSystem)?.let { " (${it.label})" } ?: "")
								)
						),
					style = type.muted,
				)
		}
		Labelled("Partition scheme", help = plan.scheme.note) {
			Segmented(
				Scheme.entries.toPersistentList(),
				plan.scheme,
				{ it.label },
				tag = "format-scheme",
				enabled = !driving.running,
			) { plan = plan.copy(scheme = it) }
		}
		Labelled(
			"File system",
			help =
				missing?.let { "This machine cannot make it: it $it" } ?: plan.fileSystem.note,
		) {
			Select(
				formats,
				formats.firstOrNull { it.fileSystem == plan.fileSystem }
					?: FormatChoice(plan.fileSystem),
				{ it.fileSystem.label + (it.missing?.let { needs -> " ($needs)" } ?: "") },
				Modifier.fillMaxWidth().testTag("format-filesystem"),
				wrong = { it.missing != null },
			) { plan = plan.copy(fileSystem = it.fileSystem) }
		}
		Labelled("Volume label") {
			Field(
				plan.label,
				{ plan = plan.copy(label = it) },
				Modifier.fillMaxWidth().testTag("format-label"),
				hint = "None",
				readOnly = driving.running,
			)
			refusal?.let {
				Text(
					it,
					style = type.muted.copy(color = palette.dangerText),
					modifier = Modifier.testTag("format-refusal"),
				)
			}
		}
		CheckBox(
			"Quick format",
			!plan.full,
			Modifier.testTag("format-quick"),
			enabled = !driving.running,
		) { plan = plan.copy(full = !it) }
		if (plan.full)
			Text(
				"The whole device is written over with zeros first, which takes as long as filling it.",
				style = type.muted,
			)

		if (driving.running)
			Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
				val progress = volume.doing?.progress

				Text(
					progress?.let { "Formatting: ${(it * 100).toInt()}%" } ?: "Formatting…",
					style = type.body,
					modifier = Modifier.testTag("format-progress"),
				)
				progress?.let { ProgressBar(it, Modifier.fillMaxWidth()) }
			}
		else
			Row(
				verticalAlignment = Alignment.CenterVertically,
				horizontalArrangement = Arrangement.spacedBy(Space.s),
			) {
				GlyphIcon(Glyph.Warning, palette.dangerText, type.icon)
				Text(
					"Everything on $name will be erased.",
					style = type.body.copy(color = palette.dangerText),
					modifier = Modifier.testTag("format-warning"),
				)
			}
		Failure(driving)
	}
}

/** The window that names a volume: its label, as its file system holds one. */
@Composable
private fun RenameLayer(
	driving: Driving,
	volume: Volume,
	onEvent: (BrowserEvent) -> Unit,
) {
	val type = LocalType.current
	val field = remember { FocusRequester() }
	var label by remember(driving.volume) { mutableStateOf(driving.of.label) }
	val refusal = driving.of.renames(label)

	fun apply() {
		if (!driving.running && refusal == null)
			onEvent(BrowserEvent.Drive(DriveAct.Rename(driving.volume, label)))
	}

	fun close() {
		if (!driving.running)
			onEvent(BrowserEvent.AskingDrive(null))
	}

	Modal(
		"Rename ${driving.of.label}",
		onDismiss = ::close,
		width = ModalWidth.Small,
		tag = "rename-drive",
		focus = field,
		leading = waiting(driving),
		buttons = {
			ButtonRow(
				Act(
					"Rename",
					"rename-drive-apply",
					enabled = !driving.running && refusal == null,
					onClick = ::apply,
				),
				secondary =
					listOf(
						Act("Cancel", "rename-drive-cancel", enabled = !driving.running, onClick = ::close),
					).toPersistentList(),
			)
		},
	) {
		Labelled(
			"Volume label",
			help =
				FileSystem.of(volume.fileSystem)?.let {
					"A ${it.label} volume"
				},
		) {
			Field(
				label,
				{ label = it },
				Modifier.fillMaxWidth().testTag("rename-drive-label"),
				focus = field,
				readOnly = driving.running,
				onKey = { key ->
					(key.key == Key.Enter && key.type == KeyEventType.KeyDown).also {
						if (it)
							apply()
					}
				},
			)
			// Said once something is typed that cannot be: not of the name it already has, which is where it starts.
			refusal?.takeIf { label != driving.of.label }?.let {
				Text(
					it,
					style = type.muted.copy(color = LocalPalette.current.dangerText),
					modifier = Modifier.testTag("rename-drive-refusal"),
				)
			}
		}
		if (volume.at != null)
			Text(
				"It is unmounted, renamed and mounted again: windows showing it go home.",
				style = type.muted,
			)
		Failure(driving)
		LaunchedEffect(Unit) { field.requestFocus() }
	}
}

/** What unlocks an encrypted volume, asked: typed as dots, and kept nowhere. */
@Suppress("DEPRECATION") // A value-based field is drawn as dots this way.
@Composable
private fun UnlockLayer(
	driving: Driving,
	volume: Volume,
	onEvent: (BrowserEvent) -> Unit,
) {
	val field = remember { FocusRequester() }
	var passphrase by remember(driving.volume) { mutableStateOf("") }

	fun unlock() {
		if (!driving.running && passphrase.isNotEmpty())
			onEvent(BrowserEvent.Drive(DriveAct.Unlock(driving.volume, passphrase), open = true))
	}

	fun close() {
		if (!driving.running)
			onEvent(BrowserEvent.AskingDrive(null))
	}

	Modal(
		"Unlock ${volume.label}",
		onDismiss = ::close,
		width = ModalWidth.Small,
		tag = "unlock",
		focus = field,
		leading = waiting(driving),
		buttons = {
			ButtonRow(
				Act(
					"Unlock",
					"unlock-apply",
					enabled = !driving.running && passphrase.isNotEmpty(),
					onClick = ::unlock,
				),
				secondary =
					listOf(
						Act("Cancel", "unlock-cancel", enabled = !driving.running, onClick = ::close),
					).toPersistentList(),
			)
		},
	) {
		Labelled("Passphrase") {
			Field(
				passphrase,
				{ passphrase = it },
				Modifier.fillMaxWidth().testTag("unlock-passphrase"),
				focus = field,
				readOnly = driving.running,
				onKey = { key ->
					(key.key == Key.Enter && key.type == KeyEventType.KeyDown).also {
						if (it)
							unlock()
					}
				},
				colouring = PasswordVisualTransformation(),
			)
		}
		Failure(driving)
		LaunchedEffect(Unit) { field.requestFocus() }
	}
}

/** What stopping prism's work so as to leave is called on the button that asks for it, as [volume] leaves by [offer]. */
private fun forcing(volume: Volume, offer: Offer): String =
	when (offer) {
		Offer.Unmount -> "Force unmount"
		else ->
			when (volume.removal) {
				Removal.PowerOff -> "Force remove"
				Removal.Eject -> "Force eject"
				Removal.Disconnect -> "Force disconnect"
				Removal.Unmount, null -> "Force unmount"
			}
	}

/** How long the button that stops prism's work on a volume cannot be pressed: long enough to read what it does. */
internal const val FORCE_AFTER_SECONDS = 3

/** What is said of work a volume waits for: what it is, and how much is left to it where it counts. */
internal fun saidOf(working: Working): String =
	"${working.what} is in progress." +
		working.left
			?.let { " $it ${if (it == 1) "item" else "items"} remaining." }
			.orEmpty()

/** What is said of [volume] once it has left by [offer]: that it may be taken out, or that it is no longer mounted. */
private fun gone(volume: Volume, offer: Offer): String =
	when {
		offer == Offer.Unmount || volume.removal == Removal.Unmount || volume.removal == null ->
			"${volume.label} was unmounted safely."
		volume.removal == Removal.Disconnect -> "${volume.label} was disconnected safely."
		else -> "${volume.label} may be safely removed."
	}

/**
 * The window that waits for a volume prism is at work on to leave. While it waits it says what the work is and how
 * much is left to it, as the volume service has it now, and offers to stop the work: in red, and not to be pressed
 * for the first [FORCE_AFTER_SECONDS] seconds, which the button counts down in the room its words will have. The
 * keyboard is on Cancel, so that a key pressed in passing leaves the volume where it is. When the work ends the
 * volume leaves by itself, and the window says that it has. The volume is named once in each thing it says.
 */
@Composable
internal fun LeaveLayer(
	leaving: Leaving,
	drives: Drives,
	onEvent: (BrowserEvent) -> Unit,
) {
	val palette = LocalPalette.current
	val type = LocalType.current
	val volume = drives.volume(leaving.of.key) ?: leaving.of
	val offer = leaving.act.offer
	val name = leaving.of.label
	val cancel = remember { FocusRequester() }
	var seconds by remember(leaving.act) { mutableStateOf(FORCE_AFTER_SECONDS) }
	val left = leaving.phase.gone
	val waiting = leaving.phase == Leaving.Phase.Waiting

	fun close() = onEvent(BrowserEvent.Stayed)

	Modal(
		if (left)
			gone(leaving.of, offer)
		else
			"Waiting to ${leaving.of.labelOf(offer).replaceFirstChar(Char::lowercase)}",
		onDismiss = ::close,
		width = ModalWidth.Small,
		tag = "leaving",
		focus = cancel,
		leading = {
			if (left)
				GlyphIcon(
					Glyph.Check,
					palette.accentText,
					type.icon,
					Modifier.testTag("leaving-left"),
				)
			else
				Spinner(palette.accentText, type.icon)
		},
		buttons = {
			Row(
				Modifier.fillMaxWidth(),
				verticalAlignment = Alignment.CenterVertically,
				horizontalArrangement = Arrangement.spacedBy(Space.s, Alignment.End),
			) {
				PushButton(
					if (left) "OK" else "Cancel",
					Emphasis.Secondary,
					enabled = true,
					Modifier.testTag("leaving-cancel"),
					cancel,
					onClick = ::close,
				)
				if (!left)
					Box(contentAlignment = Alignment.Center) {
						val words = forcing(leaving.of, offer)

						// Its words, unseen, are the room the count is given: the button is as wide before as after.
						if (seconds > 0)
							PushButton(words, Emphasis.Danger, enabled = false, Modifier.alpha(0f)) {}
						PushButton(
							if (seconds > 0)
								"$seconds"
							else
								words,
							Emphasis.Danger,
							enabled = waiting && seconds == 0,
							(
								if (seconds >
									0
								)
									Modifier.matchParentSize()
								else
									Modifier
							).testTag("leaving-force"),
						) { onEvent(BrowserEvent.Drive(leaving.act, pressing = Pressing.Force)) }
					}
			}
		},
	) {
		when (leaving.phase) {
			Leaving.Phase.Waiting -> {
				Text(
					volume.held
						.takeIf { it.isNotEmpty() }
						?.joinToString("\n", transform = ::saidOf)
						?: "Finishing…",
					style = type.body,
					modifier = Modifier.testTag("leaving-doing"),
				)
				Text(
					"$name will be ${leaving.of.said(offer)} when complete. " +
						"Interruption may leave the drive or its files in an invalid state.",
					style = type.muted,
				)
			}
			// What is still to stop, as the volume service has it now.
			Leaving.Phase.Forcing ->
				Text(
					"Stopping ${volume.held.joinToString { it.within }.ifEmpty { "operations" }}…",
					style = type.body,
					modifier = Modifier.testTag("leaving-doing"),
				)
			Leaving.Phase.Left -> Text("All operations complete.", style = type.body)
			Leaving.Phase.Stopped -> Text("Operations cancelled.", style = type.body)
		}
		LaunchedEffect(leaving.act) {
			cancel.requestFocus()
			while (seconds > 0) {
				delay(1000)
				seconds--
			}
		}
	}
}
