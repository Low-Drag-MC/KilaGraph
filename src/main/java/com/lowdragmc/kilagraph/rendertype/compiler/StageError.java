package com.lowdragmc.kilagraph.rendertype.compiler;

import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * A stage-affinity violation found during compilation: a node was pulled into a stage its
 * {@link StageAffinity} forbids. Surfaced to the editor (preview panel / log) so the user can see
 * which node is misused, and used by the runtime to refuse building an invalid pipeline.
 *
 * @param reason what is wrong when it is not the affinity ({@link StageAffinity#ANY} then): the node reads something
 *               the program it is in cannot have. Null for an affinity violation.
 */
public record StageError(UUID nodeUid, String nodeName, ShaderStage usedIn, StageAffinity affinity,
                         @Nullable Component reason) {

    public StageError(UUID nodeUid, String nodeName, ShaderStage usedIn, StageAffinity affinity) {
        this(nodeUid, nodeName, usedIn, affinity, null);
    }

    /** Human-readable description, e.g. "Normal: VERTEX_ONLY node used in FRAGMENT stage". */
    public String message() {
        if (reason != null) return nodeName + ": " + reason.getString();
        return nodeName + ": " + affinity + " node used in " + usedIn + " stage";
    }
}
