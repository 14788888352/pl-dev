package android.content.pm;

public class ApplicationInfo {
    public String packageName;
    public String sourceDir;
    public String publicSourceDir;
    public String[] splitNames;
    public String[] splitSourceDirs;
    public String[] splitPublicSourceDirs;
    public String[] sharedLibraryFiles;
    public String processName;
    public int uid;

    public ApplicationInfo() {}

    public ApplicationInfo(ApplicationInfo other) {
        packageName = other.packageName;
        sourceDir = other.sourceDir;
        publicSourceDir = other.publicSourceDir;
        // Deliberately shallow, matching Android ApplicationInfo's copy constructor.
        splitNames = other.splitNames;
        splitSourceDirs = other.splitSourceDirs;
        splitPublicSourceDirs = other.splitPublicSourceDirs;
        sharedLibraryFiles = other.sharedLibraryFiles;
        processName = other.processName;
        uid = other.uid;
    }
}
