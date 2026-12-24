# ChangeLogs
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

## v26.3.1.2
* Added double precision vectors (Vector 2/3/4 (Double)) and a Precision option on Make Vector and the Vec2/Vec3/Vec4 conversions, for positions far from the world origin
* Added a Precision option to the Minecraft nodes that give a position (entity position, eye position, damage source info, AABB centre, block pos to vector, raycasts): a newly placed node gives a double vector, one from an older graph keeps float
* Changed the position inputs of Minecraft nodes to double vectors, so a far position is not rounded on the way in; saved graphs load as before
* Added a World (Camera Relative) space to the shader graph's Position and Transform nodes, and a Tiled World Position node, for world-aligned effects that stay exact far from the origin, with or without a shaderpack
* Added an overridable ShaderGraphCompiler#exposedVariable, letting a host read an exposed variable its own way, such as a value per drawn object, instead of as a material field
* Added RenderTypeGraphView#showsSetting, letting a host graph type hide the render settings rows it pins
* Added an overridable ShaderGraphCompiler#defaultClipPosition (with isPositionDisplaced), so a host can emit the same gl_Position as its own shaders when no position block drives it
* Fixed Set Var and subgraph inputs and outputs keeping a value as the wire carried it: a variable now holds the type it declares (number kind, vector width and precision, text for a String)
* Fixed a variable or constant of the Vector type failing to save a value that is not three floats wide, and reading as nothing when it holds one
* Fixed Equals and Not Equals never matching a float vector with a double one of the same components; List Contains, List Index Of and List Remove now compare the way Equals does, for vectors and for numbers of different kinds
* Fixed every KilaGraph surface losing its shading under a shaderpack when two graphs in use have a constant curve, and curves (and gradients in the vertex stage) not working there at all
* Fixed the node preview of the Fog Distance and Projection From Position nodes not drawing
* Fixed an exec output published as null keeping what its slot held
* Requires LDLib2 26.3.2.52 or newer

## v26.3.1.1
* Added an Enum node, picking one value of an enum from a list
* Added a type option to Equals and Not Equals: pick a type and every input becomes that type, so an unwired input can be set to one of its values (such as an enum's)
* Added EvaluationEnvironment#onVariableSet, told after every SetVar so a host can notify where the write happens

## v26.3.1.0.1
* Fixed improved transparency (order-independent transparency) losing the light a premultiplied surface carries at zero alpha, and faint or zero-alpha additive and premultiplied surfaces writing the far plane into the depth where they are the only translucent surface

## v26.3.1.0
* Added Iris 1.11.7 support for NeoForge 26.3: a shaderpack draws render type graphs with its own entity programs, running their shading, textures, per-material values and vertex displacement there, and casting their shadows
* Improved shaderpack reloads, now about 4 times faster: graph surfaces are injected only into the entity programs they draw with
* Improved the shaderpack surface cache, keeping only the surfaces in use and the 32 most recently released in the pack's programs
* Fixed a shaderpack failing to load once its programs can't hold every graph's uniforms and samplers; a graph that doesn't fit is left out of them, with a warning
* A shaderpack draws graphs with the entity vertex format, one RGBA8 target and no instance data; others keep their own shader, unlit by the pack
* Iris runs on the OpenGL backend only, and turns improved transparency off while its shaders are enabled

## v26.3.0.16.a
* Fixed int and bool material uniforms being written as float bits

## v26.3.0.16
* Added a nearest-entity node
* Added the damage source as a graph type, with nodes to read one, test it against a damage type tag, build one and hurt with it
* Added NBT Copy, and a copy pin on NBT Set, NBT Path Set and NBT Remove (they still write in place by default)
* Added colour to vector conversion: a colour wired into a vector pin reads as its red, green and blue
* Changed a pure node to be worked out again for each exec node that reads it, as Unreal does
* Fixed loops, subgraph returns and reads after a flow not seeing the last write; For and ForEach re-read their count and list before each iteration
* Fixed an exec node's published outputs being lost when an output it did not publish is read
* Improved port labels: a port's display is a lang key with its text as fallback, and undisplayed ports use kg.pin.<id> keys with the id in words as fallback

## v26.3.0.15
* hello 26.3!
* Added improved transparency (order-independent transparency) support to render type graphs; a blend it can't express (multiply, subtract, min, max, invert, glint) draws in the solid phase with either setting, as vanilla's glint does
* Added prepareInstanced, preparing an instanced draw before its render pass for executing in one, and a drawInstanced that draws into a given target
* Improved a draw's values: it binds the values, textures, instances and transforms its render type was prepared with, like Minecraft's own per-draw transforms
* Improved generated pipelines, now freed once their last material is closed
* Improved the editor's previews, whose shaders now compile in the background instead of stalling the editor on every edit
* Fixed a closed material's render type failing the frame when still submitted; its draws are skipped
* Removed the render type Output Target setting: 26.3 draws a render type in the pass it is drawn in
* Extra colour targets are written by a draw into a pass that has them (drawInstanced, colorTargetPass); a draw in Minecraft's own passes writes the main target
* The Iris integration is off until Iris is released for NeoForge 26.3

## v26.2.0.15
* hello 26.2!

## v26.1.0.15
* Added quaternion type and rotation nodes (axis angle, euler, from-to, compose, inverse, slerp, rotate vector, angle between, Vec4 bridge)
* Added vector nodes (direction to, set length, slerp, perpendicular, wrap, Vec2/Vec3/Vec4 conversions)
* Added math nodes (wrap, snap, step, smoothstep, inverse lerp, delta angle, move towards, nearly equal, wave)
* Added hyperbolic sine, cosine and tangent to the Trig node
* Added a per-node declaration of whether a graph may run it off the game thread
* Added a variable store access API
* Added a Set Var that points at a variable's declaration instead of at its spelling
* Added setSampler, binding a Sampler2D value's params and not only its texture
* Improved the item library's constant types, now derived rather than hand-listed (Chunk Pos is no longer offered as a constant it cannot edit)
* Fixed a node's declared ports landing below the dynamic ones it defines
* Fixed a port with no accessor losing the editor its own type registered
* Fixed a loaded pin's constant keeping the type it was saved under instead of the pin's declared type

## v26.1.0.14
* Fixed a variable with a null default crashing
* Added the exec pin a node was entered through, and the Do Once, Do N, Flip Flop, Multi Gate and Toggle Gate nodes
* Added retainExecOutputs for exec node output cache
* Added object transform API slots
* Fixed DynamicTransforms being declared on pipelines that never bind it

## v26.1.0.13
* Refactored Vector nodes of blueprint
* Added tangent space support to the shader graph
* Added the missing node wiki entries for ports and options

## v26.1.0.12
* Fixed whole numbers exact in math, compare, bitwise and convert nodes
* Fixed collection ports the canonical LIST handle instead of the bare class
* Improved one prepared graph be executed by several threads

## v26.1.0.11
* Added LDLib2 UI nodes (element, style, stylesheet, animation, event, drag, sync, binding, rpc, xml, template, context)
* Added multi-line text node
* Improved node library grouping (mc and ui parent groups)

## v26.1.0.10
* Added Minecraft nodes (entity, player, level, block, item, container, redstone, enchantment, potion, recipe, loot, mining, tag, nbt, text, regex)
* Added info context nodes
* Added vector types and vector nodes
* Improved blueprint execution performance
* Improved subgraph host context
* Unified mc_ node prefix
* Fixed breakpoints on loop, sequence and subgraph entry nodes
* Container pins are now ResourceHandler; removed Container Set (26.1 has no usable overwrite operation)
* World Bounds reports minY/maxY per 26.1; Comparator Output gained a side input
* Removed the exhaustion output from Player Food (no longer readable in 26.1)

## v26.1.0.9
* Added HDR Support

## v26.1.0.8
* Bump up ldlib2
* Improved APIs
* Added node descriptions
* Added Gate Check for iris format compat

## v26.1.0.7
* Bump up ldlib2

## v26.1.0.6
* Added geometry nodes
* Added iris compat

## v26.1.0.5
* Added preview mode persisted
* Added shader gradient support

## v26.1.0.4
* Added Light Ubo + Global Ubo
* Added more tooltips
* Removed unused tests

## v26.1.0.3
* Fixed wire portal
* Emit exec-flow ports before data ports
* Fixed ScreenPosition

## v26.1.0.1
init