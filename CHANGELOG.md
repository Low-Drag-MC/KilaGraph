## v26.4.1.2
* hello 26.4! It has everything in v26.3.1.2
* Added Iris 1.12.5 support for NeoForge 26.4, on the Vulkan backend as well as OpenGL
* Added drawing into render passes of any colour and depth format: a generated pipeline is compiled for each kind of pass it draws in
* Added RenderTypeFactory.createUncompiledMaterial, for a renderer that draws a graph through its own pipelines: it holds the graph's values and compiles nothing
* Changed which graphs a shaderpack draws: every one with a position in its vertex format and no instance data, whatever its colour format; its extra colour targets are not written there
* Changed graphs that read Instance Data to not be drawn in the level while a shaderpack is in use, as Iris now skips what a pack has no program for; draw them in RenderLevelStageEvent.AfterLevel instead
* Improved Scene Color under a shaderpack, now captured in the pack's own colour format
* Improved the editor's previews: with improved transparency on they draw through it as the level does, and compile for it in the background
* Fixed a surface turning dark under a shaderpack where its colour goes below zero
* Requires LDLib2 26.4.2.52 or newer