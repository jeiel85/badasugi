# OkHttp 은 자체 consumer 규칙을 싣고 온다. 앱이 reflection 으로 읽는 것은 없다.

# JNI: 네이티브 메서드와, C++ 이 이름으로 부르는 진행 알림 메서드
-keepclasseswithmembernames,includedescriptorclasses class com.jeiel85.badasugi.engine.WhisperNative {
    native <methods>;
}
-keep interface com.jeiel85.badasugi.engine.WhisperNative$ProgressListener { *; }
-keep class * implements com.jeiel85.badasugi.engine.WhisperNative$ProgressListener {
    void onProgress(int);
}
