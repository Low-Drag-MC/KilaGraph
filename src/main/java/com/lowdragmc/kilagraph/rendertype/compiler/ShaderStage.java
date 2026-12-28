package com.lowdragmc.kilagraph.rendertype.compiler;

/** The shader stages a node can be compiled into: the two of a drawing program, or a compute kernel. */
public enum ShaderStage {
    VERTEX,
    FRAGMENT,
    COMPUTE
}
