# Как предложить изменения · Contributing

[Русский](#русский) · [English](#english)

## Русский

В отчёте об ошибке укажите модель устройства, версию прошивки, версию лаунчера и номер сборки OFlow. Опишите, как воспроизвести сбой и какой результат ожидали. Если прикладываете диагностику, проверьте её на личные данные. [Сообщить об ошибке](https://github.com/Kostubet/OFlow/issues/new/choose)

Сделайте изменения в отдельной ветке и откройте pull request к `main`. Для сборки понадобятся JDK 21 и Android SDK API 37. Запустите команду ниже. На Windows замените `./gradlew` на `.\gradlew.bat`. [Архитектура модуля](ARCHITECTURE.md)

~~~sh
./gradlew :app:assembleRelease :app:lintRelease :app:testDebugUnitTest
~~~

В pull request опишите, что изменилось и как вы это проверили. Для изменений лаунчера или System UI укажите прошивки и устройства, на которых проводили проверку.

## English

Include the device model, firmware version, launcher version, and OFlow build number in bug reports. Describe the steps to reproduce the issue and the expected result. Check diagnostic files for personal information before attaching them. [Report a bug](https://github.com/Kostubet/OFlow/issues/new/choose)

Make your changes on a separate branch and open a pull request against `main`. You’ll need JDK 21 and Android SDK API 37. Run the command above, using `.\gradlew.bat` on Windows. [Module architecture](ARCHITECTURE.md)

In your pull request, describe what changed and how you verified it. For launcher or System UI changes, include the devices and firmware versions you tested on.
