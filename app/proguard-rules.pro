# Regras R8 mínimas e específicas para a build Release do AnoteVocê.
# As regras de preservação de Room, DataStore, Lifecycle/ViewModel, Coroutines e componentes do Manifest
# já são fornecidas automaticamente por proguard-android-optimize.txt, aapt_rules.txt e pelas
# consumer-rules embutidas nas bibliotecas AndroidX.

# Mantém números de linha nos stack traces para simbolização via mapping.txt,
# ocultando o nome original dos arquivos-fonte em builds Release.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
