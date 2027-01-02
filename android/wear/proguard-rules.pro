# Зберігаємо номери рядків для зрозумілих стектрейсів у разі збою
-keepattributes SourceFile,LineNumberTable

# Компоненти плитки й LaunchAction (CmdActivity::class.java.name)
-keep class io.github.vlgook.kstarboiler.wear.BoilerTile
-keep class io.github.vlgook.kstarboiler.wear.CmdActivity
-keep class io.github.vlgook.kstarboiler.wear.StatusListener
