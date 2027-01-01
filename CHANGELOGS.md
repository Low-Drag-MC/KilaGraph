# ChangeLogs
## v21.1.0.22
* Added compute shaders: `ComputeGraphCompiler` turns node graphs into compute kernels, with `Std140Layout` for what is in their uniform blocks. What a shader and a compute graph have in common is now `GlslGraphCompiler`
* Added hooks for mods that compile graphs of their own: which variables are exposed, values that change while a program runs, errors of a stage, and the subgraph calls a node is within or that were not found
* Added functions to the Expression node, written only once into the shader for nodes with the same text
* Improved the editors of curves and gradients: they are those of LDLib2 now, with typed values, presets and tangent modes; the protected members of `CurveSelector` and `GradientColorSelector` are gone
* Improved the names of ports and options of shader nodes, which can be translated now
* Fixed curves in shaders ignoring how far their handles reach and their steps; they now look as in the editor, so saved graphs with such curves can look slightly different
* Fixed curves and gradients in the inspector not following changes made elsewhere
* Fixed subgraphs giving only the x of a Dynamic value
* Fixed the Normalize node giving NaN for a zero vector; it gives zero now
* Fixed a vector into an int or bool input, or into the Noise Sine Wave node, failing to compile
* Fixed ports of the Expression node refusing names like `sample` and `shared`
* Fixed two variables failing to compile when neither name has a Latin letter
* Requires LDLib2 2.2.54 or newer

## v21.1.0.21.a
* Fixed dropping a variable on the canvas of a shader graph offering Set, which only a blueprint can run; it now places the variable right away

## v21.1.0.21
* Added Iris shader pack support: a render type made from a shader graph is drawn with the pack's own programs, so the pack lights, shadows and fogs it like the rest of the world
* Added a Shading Model setting to the shader graph: a Lit graph describes a surface and is lit and fogged by the renderer, by the shader pack with one on and vanilla-style without; saved graphs stay Unlit
* Added surface blocks for lit graphs: Normal, Smoothness, Metallic, Ambient Occlusion, Height, Porosity, Subsurface and Emissiveness
* Added an Under a Shader Pack option to the Emission block: Glow lets the pack draw it as a glow, As Is keeps the color exactly as given
* Added a Refraction block, bending what is seen through a surface by an offset, an index of refraction or its normal; it is drawn by hosts that support it, not by KG's own render types
* Added a World Environment node, giving the sun and moon direction, time of day, weather, sky color, the light and fluid at the camera and more
* Added a Render Environment Switch node, picking one input without a shader pack and the other with one
* Added an Auto mode to the Vertex Color node, now its default: Mix Light in an unlit graph, the raw color in a lit one
* Added editor warnings for a graph a shader pack cannot draw, and for a lit graph that lights or fogs its color twice
* Added ShaderGraphCompiler#compileSurface and the pack variant API, letting a host draw its own graphs and geometry with a shader pack's programs
* Fixed the Spherical and Cylindrical Distance nodes failing to compile
* Fixed a shader graph variable named like one of the compiler's own names (such as Time or alpha) clashing with it
* Fixed a variable or constant of the Vector type that is not three floats wide reading as nothing
* Fixed Equals, Not Equals and the list search nodes never matching a float vector with a double one

## v21.1.0.20
* Added double precision vectors (Vector 2/3/4 (Double)) and a Precision option on Make Vector and the Vec2/Vec3/Vec4 conversions, for positions far from the world origin
* Added a Precision option to the Minecraft nodes that give a position (entity position, eye position, damage source info, AABB centre, block pos to vector, raycasts): a newly placed node gives a double vector, one from an older graph keeps float
* Changed the position inputs of Minecraft nodes to double vectors, so a far position is not rounded on the way in; saved graphs load as before
* Added a World (Camera Relative) space to the shader graph's Position and Transform nodes, and a Tiled World Position node, for world-aligned effects that stay exact far from the origin
* Added the built-in uniform kg_CameraBlockPosInt (the camera's block as an ivec3); a host that binds KG's built-in uniforms itself has to supply it
* Fixed Set Var and subgraph inputs and outputs keeping a value as the wire carried it: a variable now holds the type it declares (number kind, vector width and precision, text for a String)
* Fixed a variable or constant of the Vector type failing to save a value that is not three floats wide
* Requires LDLib2 2.2.52 or newer

## v21.1.0.19
* Added an overridable ShaderGraphCompiler#exposedVariable, letting a host read an exposed variable its own way, such as a value per drawn object, instead of as a material field

## v21.1.0.18
* Added RenderTypeGraphView#showsSetting, letting a host graph type hide the render settings rows it pins
* Added an overridable ShaderGraphCompiler#defaultClipPosition, so a host can emit the same gl_Position as its own shaders when no position block drives it
* Fixed generated shaders sampling the overlay or lightmap without declaring Sampler1/Sampler2
* Fixed the Mix Light node not declaring the light directions it reads
* Fixed an exec output published as null keeping what its slot held

## v21.1.0.17
* Added an Enum node, picking one value of an enum from a list
* Added a type option to Equals and Not Equals: pick a type and every input becomes that type, so an unwired input can be set to one of its values (such as an enum's)
* Added EvaluationEnvironment#onVariableSet, told after every SetVar so a host can notify where the write happens

## v21.1.0.16
* Added a nearest-entity node
* Added the damage source as a graph type, with nodes to read one, test it against a damage type tag, build one and hurt with it
* Added NBT Copy, and a copy pin on NBT Set, NBT Path Set and NBT Remove (they still write in place by default)
* Added colour to vector conversion: a colour wired into a vector pin reads as its red, green and blue
* Changed a pure node to be worked out again for each exec node that reads it, as Unreal does
* Fixed loops, subgraph returns and reads after a flow not seeing the last write; For and ForEach re-read their count and list before each iteration
* Fixed an exec node's published outputs being lost when an output it did not publish is read
* Improved port labels: a port's display is a lang key with its text as fallback, and undisplayed ports use kg.pin.<id> keys with the id in words as fallback

## v21.1.0.15
* Added quaternion type and rotation nodes (axis angle, euler, from-to, compose, inverse, slerp, rotate vector, angle between, Vec4 bridge)
* Added vector nodes (direction to, set length, slerp, perpendicular, wrap, Vec2/Vec3/Vec4 conversions)
* Added math nodes (wrap, snap, step, smoothstep, inverse lerp, delta angle, move towards, nearly equal, wave)
* Added a per-node declaration of whether a graph may run it off the game thread
* Added a variable store access API
* Added a Set Var that points at a variable's declaration instead of at its spelling
* Added setSampler, binding a Sampler2D value's params and not only its texture
* Fixed a node's declared ports landing below the dynamic ones it defines
* Fixed a port with no accessor losing the editor its own type registered
* Fixed a loaded pin's constant keeping the type it was saved under instead of the pin's declared type

## v21.1.0.14
* Fixed a variable with a null default crashing
* Added the exec pin a node was entered through
* Added retainExecOutputs for exec node output cache
* Added retainExecOutputs

## v21.1.0.13
* Refactored Vector nodes of blueprint
* Added tangent space support to the shader graph
* Added the missing node wiki entries for ports and options

## v21.1.0.12
* Fixed whole numbers exact in math, compare, bitwise and convert nodes
* Fixed collection ports the canonical LIST handle instead of the bare class
* Improved one prepared graph be executed by several threads

## v21.1.0.11
* Added LDLib2 UI nodes (element, style, stylesheet, animation, event, drag, sync, binding, rpc, xml, template, context)
* Added multi-line text node
* Improved node library grouping (mc and ui parent groups)

## v21.1.0.10
* Added Minecraft nodes (entity, player, level, block, item, container, redstone, enchantment, potion, recipe, loot, mining, tag, nbt, text, regex)
* Added info context nodes
* Added vector types and vector nodes
* Improved blueprint execution performance
* Improved subgraph host context
* Unified mc_ node prefix
* Fixed breakpoints on loop, sequence and subgraph entry nodes

## v21.1.0.9
* Added HDR Support

## v21.1.0.8
* Added node description

## v21.1.0.7
* Added geometry nodes
* Improved camera data
* Improved APIs

## 21.1.0.5
* Added preview mode persisted
* Added shader gradient support

## 21.1.0.4
* Added Light Ubo + Global Ubo
* Added more tooltips
* Removed unused tests

## 21.1.0.3
* Fixed wire portal
* Emit exec-flow ports before data ports
* Fixed ScreenPosition

## 21.1.0.1
init