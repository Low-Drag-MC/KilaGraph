## v21.1.0.18
* Added RenderTypeGraphView#showsSetting, letting a host graph type hide the render settings rows it pins
* Added an overridable ShaderGraphCompiler#defaultClipPosition, so a host can emit the same gl_Position as its own shaders when no position block drives it
* Fixed generated shaders sampling the overlay or lightmap without declaring Sampler1/Sampler2
* Fixed the Mix Light node not declaring the light directions it reads
* Fixed an exec output published as null keeping what its slot held