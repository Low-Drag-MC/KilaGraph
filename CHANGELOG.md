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