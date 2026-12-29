# Keep the IME service, launcher activity and custom keyboard classes so R8
# can optimize the release build without stripping or renaming entry points.
# InputMethodService subclasses are instantiated by the framework from the
# manifest and must never be removed or minified.
-keep class * extends android.inputmethodservice.InputMethodService { *; }
-keep class com.venomcoeg.devkey.** { *; }

# Android inflates these views from XML through their (Context, AttributeSet)
# constructors; keep all View constructors as a safety net.
-keepclassmembers class * extends android.view.View {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}

-keepattributes Signature,InnerClasses,EnclosingMethod
