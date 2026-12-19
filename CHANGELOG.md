## v21.1.0.20
* Added double precision vectors (Vector 2/3/4 (Double)) and a Precision option on Make Vector and the Vec2/Vec3/Vec4 conversions, for positions far from the world origin
* Added a Precision option to the Minecraft nodes that give a position (entity position, eye position, damage source info, AABB centre, block pos to vector, raycasts): a newly placed node gives a double vector, one from an older graph keeps float
* Changed the position inputs of Minecraft nodes to double vectors, so a far position is not rounded on the way in; saved graphs load as before
* Added a World (Camera Relative) space to the shader graph's Position and Transform nodes, and a Tiled World Position node, for world-aligned effects that stay exact far from the origin
* Added the built-in uniform kg_CameraBlockPosInt (the camera's block as an ivec3); a host that binds KG's built-in uniforms itself has to supply it
* Fixed Set Var and subgraph inputs and outputs keeping a value as the wire carried it: a variable now holds the type it declares (number kind, vector width and precision, text for a String)
* Fixed a variable or constant of the Vector type failing to save a value that is not three floats wide
* Requires LDLib2 2.2.52 or newer