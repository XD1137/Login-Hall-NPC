package cn.mits.loginhall.api;

/** Compile-time copy; Login-Hall provides the actual API at runtime. */
public interface LobbyExtension {
    void onEnable() throws Exception;
    default void onDisable() throws Exception { }
}
