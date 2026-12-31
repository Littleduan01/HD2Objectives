package com.myhd2.hd2objectives.core;

/**
 * Everything needed to build one objective instance.
 *
 * <p>Separated from {@link ObjectiveInstance} so the type-specific components can be constructed
 * with an id that already exists. The instance is built first, from this request, and the
 * components are handed the finished instance — which is the only way an interaction component can
 * stamp its own session key with the objective's id without a placeholder value that could
 * escape.
 *
 * <p>{@code seed} and {@code serial} are supplied rather than derived here: the registry owns the
 * mission's serial counter and the mission context owns the seed, and deriving either in two
 * places is how two clients end up computing different radar targets.
 *
 * <p><b>The world is a string.</b> Section 7 requires the runtime instance to be a pure-JDK
 * object so the whole state machine can be simulated offline (section 40). The server layer
 * converts its own dimension key to this string at the boundary and back when it needs a level.
 *
 * <p>Pure JDK: part of the offline self-test subset.
 */
public record ObjectiveCreationRequest(String definitionId, String worldKey, int anchorX,
                                       int anchorY, int anchorZ, PlacementSource placementSource,
                                       long seed, long serial, boolean startDormant) {

    public static ObjectiveCreationRequest of(String definitionId, String worldKey, int anchorX,
                                              int anchorY, int anchorZ, PlacementSource source,
                                              long seed, long serial) {
        return new ObjectiveCreationRequest(definitionId, worldKey, anchorX, anchorY, anchorZ,
                source, seed, serial, false);
    }

    public ObjectiveCreationRequest {
        if (definitionId == null || definitionId.isBlank()) {
            throw new IllegalArgumentException("a creation request needs a definition id");
        }
        if (placementSource == null) {
            placementSource = PlacementSource.MANUAL;
        }
        if (worldKey == null) {
            worldKey = "";
        }
    }

    /** Same anchor, a deliberately dormant start (mission staging, or a debug create). */
    public ObjectiveCreationRequest asDormant() {
        return new ObjectiveCreationRequest(definitionId, worldKey, anchorX, anchorY, anchorZ,
                placementSource, seed, serial, true);
    }

    /** Same request with a different world — used when a mission layer resolves the level late. */
    public ObjectiveCreationRequest withWorld(String world) {
        return new ObjectiveCreationRequest(definitionId, world, anchorX, anchorY, anchorZ,
                placementSource, seed, serial, startDormant);
    }
}
