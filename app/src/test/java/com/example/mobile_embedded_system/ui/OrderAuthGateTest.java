package com.example.mobile_embedded_system.ui;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Приказ уходит только через {@link OrderAuth#confirm}: экран, который вызовет {@code dispatch*Command}
 * напрямую, отправит приказ без свежей аутентификации владельца. Проверка читает исходники ui/, потому что на
 * JVM без Android экраны не запустить; вызов и ворота обязаны стоять в одной строке.
 */
public class OrderAuthGateTest {

    private static final Pattern DISPATCH =
            Pattern.compile("\\.dispatch(Target|CheckIn|Hold|Return|Wipe)Command\\(");

    private static File uiSourceDir() {
        String rel = "src/main/java/com/example/mobile_embedded_system/ui";
        for (String base : new String[]{"", "app/", "mobile_app/app/"}) {
            File dir = new File(base + rel);
            if (dir.isDirectory()) {
                return dir;
            }
        }
        throw new IllegalStateException("Не найден каталог исходников ui/ от " + new File("").getAbsolutePath());
    }

    @Test
    public void everyOrderDispatchInScreensGoesThroughTheFreshAuthGate() throws IOException {
        File[] files = uiSourceDir().listFiles((dir, name) -> name.endsWith(".java"));
        int callSites = 0;
        for (File file : files) {
            if (file.getName().equals("TelemetryViewModel.java")) {
                continue; // здесь методы объявлены, а не вызываются
            }
            List<String> lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                if (DISPATCH.matcher(line).find()) {
                    callSites++;
                    assertTrue(file.getName() + ":" + (i + 1) + " отправляет приказ мимо OrderAuth.confirm: " + line.trim(),
                            line.contains("OrderAuth.confirm("));
                }
            }
        }
        assertTrue("не нашли ни одного вызова dispatch*Command: тест устарел", callSites >= 7);
    }

    @Test
    public void wipeOrderIsCoveredByTheGateAndEveryDispatchMethodOfTheViewModelIsMatched() throws IOException {
        assertTrue("вызов стирания должен ловиться стражником",
                DISPATCH.matcher("viewModel.dispatchWipeCommand(id, cb)").find());
        String vm = new String(Files.readAllBytes(new File(uiSourceDir(), "TelemetryViewModel.java").toPath()),
                StandardCharsets.UTF_8);
        Matcher declared = Pattern.compile("public void (dispatch\\w+Command)\\(").matcher(vm);
        int methods = 0;
        while (declared.find()) {
            methods++;
            assertTrue("новый приказ " + declared.group(1) + " не охвачен стражником: добавьте его в DISPATCH",
                    DISPATCH.matcher("." + declared.group(1) + "(").find());
        }
        assertTrue("dispatchWipeCommand объявлен", vm.contains("public void dispatchWipeCommand("));
        assertTrue("методов отправки приказов не меньше пяти", methods >= 5);
    }

    @Test
    public void fragmentsDoNotBypassTheGateThroughTheViewModelDirectly() throws IOException {
        File map = new File(uiSourceDir(), "MapFragment.java");
        String text = new String(Files.readAllBytes(map.toPath()), StandardCharsets.UTF_8);
        assertFalse("MapFragment снова вызывает dispatchTargetCommand без ворот",
                Pattern.compile("(?m)^\\s*viewModel\\.dispatchTargetCommand\\(").matcher(text).find());
    }
}
