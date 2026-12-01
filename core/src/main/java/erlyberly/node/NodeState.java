package erlyberly.node;

public record NodeState(
        boolean connected,
        String summary,
        boolean xrefStarted,
        boolean suspended,
        boolean manuallyDisconnected,
        String remoteNodeName,
        AppProcs appProcs
) {
}
