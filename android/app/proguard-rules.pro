# Methods invoked from Python via Chaquopy (android_runtime.py passes Backend as bridge).
-keep class io.moviedb.standalone.Backend {
    public void openMedia(java.lang.String, long, com.chaquo.python.PyObject, java.lang.String);
    public java.lang.String saveLoginImage(java.lang.String);
    public void scheduleRecovery();
}

# libmpv AAR keeps MPVLib itself; keep inner observer interfaces and constants too.
-keep class dev.jdtech.mpv.** { *; }
