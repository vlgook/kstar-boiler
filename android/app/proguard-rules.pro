# Зберігаємо номери рядків для зрозумілих стектрейсів у разі збою
-keepattributes SourceFile,LineNumberTable

# WorkManager створює Watchdog через рефлексію
-keep class io.github.vlgook.kstarboiler.Watchdog {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
