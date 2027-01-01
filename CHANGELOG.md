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