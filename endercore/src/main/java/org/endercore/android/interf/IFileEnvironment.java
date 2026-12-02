package org.endercore.android.interf;

public interface IFileEnvironment {
    String getCodeCacheDirPath();

    String getEnderCoreDirPath();

    String getInstancesDirPath();

    String getInstanceDirPath(String instanceId);

    // Sign-in data that all instances read when the launcher shares it
    String getSharedSignInDirPath();

    // A file per started game process, the launcher looks at it after the process is gone
    String getGameSessionsDirPath();

    // Files of the last game crash
    String getCrashReportDirPath();

    String getOptionsFilePath();

    String getNModsDirPath();

    String getNModDirPathFor(String uuid);

    String getCodeCacheDirPathForDex();

    String getCodeCacheDirPathForNativeLib();

    String getCodeCacheDirPathForDexOpt();

    String getCodeCacheDirPathForNMods();

    String getCodeCacheFilePathForGameAssets();

    String getCodeCacheDirPathForNModsAssets();

    void setActiveWorkspace(String instanceId);

    String getActiveWorkspaceId();

    String getInstanceCacheDirPath(String instanceId);

    String getInstanceNModsCacheDirPath(String instanceId);
}
