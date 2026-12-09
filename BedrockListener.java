package mx.puente.bedrock;

/** Lo que el plugin quiere saber de los jugadores Bedrock. Se llama desde el hilo de red. */
public interface BedrockListener {
    void onLogin(BedrockSession session, LoginInfo info);
}
