# R8 runs with the optimizing default rules (proguard-android-optimize.txt) in full mode.
# Manifest components (receivers, services, activities, widgets) are kept by the rules AGP generates from the manifest
# (class name + constructor); framework callbacks such as onReceive / onUpdate are overrides of library methods, which R8 never removes.
# The JavaScript bridge methods are kept by the @JavascriptInterface rule in the default file. org.json is part of the framework.
# AdMob and Play libraries ship their own consumer rules.
# Safety net: keep only the names and constructors of our components, so their members can still be optimized.
-keep class com.jaewook.d4timer.** extends android.content.BroadcastReceiver { <init>(...); }
-keep class com.jaewook.d4timer.** extends android.app.Service { <init>(...); }
-keep class com.jaewook.d4timer.** extends android.app.Activity { <init>(...); }
-keep class com.jaewook.d4timer.** extends android.appwidget.AppWidgetProvider { <init>(...); }
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
-dontwarn kotlin.**
