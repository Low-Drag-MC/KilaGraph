package com.lowdragmc.kilagraph.rendertype.compiler;

/**
 * A fragment block describing the surface a {@linkplain
 * com.lowdragmc.kilagraph.rendertype.RenderTypeGraph.Settings.ShadingModel#LIT lit} graph hands to whatever
 * lights it (normal, smoothness, metallic, ...). An unlit graph's colour is final, so nothing reads these there
 * (but for the normal, by the Refraction block): the graph's checks say so.
 */
public interface ILitSurfaceBlock extends IFragmentOutputBlock {
}
