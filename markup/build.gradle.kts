// Rich text as the clipboard holds it: HTML read leniently into a tree, what it means made into a document of
// Markdown's blocks and inlines, and that written as Markdown or as plain text. What "Paste as file" writes a page or a
// document copied as (browser). Knows nothing of the clipboard, and depends on nothing.
plugins {
	id("prism.kotlin-jvm")
}
