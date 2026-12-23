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