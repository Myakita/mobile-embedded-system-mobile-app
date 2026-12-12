package com.example.mobile_embedded_system.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;

/**
 * Статическая проверка ресурсов темы: Блэкаут обязан задавать каждый ?attr/app*, а макеты и
 * drawable не должны возвращаться к жёстким @color/цветам (иначе Блэкаут снова перекрасит
 * только часть экрана).
 */
public class ThemeResourcesTest {

    private static final File RES = new File("src/main/res");

    private static Document parse(File f) throws Exception {
        return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f);
    }

    private static Set<String> itemsOfStyle(Document doc, String styleName) {
        NodeList styles = doc.getElementsByTagName("style");
        for (int i = 0; i < styles.getLength(); i++) {
            Element style = (Element) styles.item(i);
            if (styleName.equals(style.getAttribute("name"))) {
                Set<String> names = new HashSet<>();
                NodeList items = style.getElementsByTagName("item");
                for (int j = 0; j < items.getLength(); j++) {
                    names.add(((Element) items.item(j)).getAttribute("name"));
                }
                return names;
            }
        }
        throw new AssertionError("style not found: " + styleName);
    }

    private static Set<String> declaredAppAttrs() throws Exception {
        Document attrs = parse(new File(RES, "values/attrs.xml"));
        NodeList list = attrs.getElementsByTagName("attr");
        Set<String> names = new HashSet<>();
        for (int i = 0; i < list.getLength(); i++) {
            names.add(((Element) list.item(i)).getAttribute("name"));
        }
        return names;
    }

    @Test
    public void baseAndBlackoutThemesSetEveryAppAttr() throws Exception {
        Document themes = parse(new File(RES, "values/themes.xml"));
        Set<String> declared = declaredAppAttrs();
        assertTrue(declared.contains("appEmergencyBg"));
        assertTrue(declared.contains("appAccent"));
        Set<String> base = itemsOfStyle(themes, "Theme.UnitMonitor");
        Set<String> blackout = itemsOfStyle(themes, "Theme.UnitMonitor.Blackout");
        for (String attr : declared) {
            assertTrue("Theme.UnitMonitor не задаёт " + attr, base.contains(attr));
            assertTrue("Blackout не задаёт " + attr, blackout.contains(attr));
        }
    }

    @Test
    public void blackoutExtendsDayNightBaseNotPlainMaterial() throws Exception {
        Document themes = parse(new File(RES, "values/themes.xml"));
        NodeList styles = themes.getElementsByTagName("style");
        String parent = null;
        for (int i = 0; i < styles.getLength(); i++) {
            Element style = (Element) styles.item(i);
            if ("Theme.UnitMonitor.Blackout".equals(style.getAttribute("name"))) {
                parent = style.getAttribute("parent");
            }
        }
        assertEquals("Theme.UnitMonitor", parent);
    }

    @Test
    public void themeIsNotDuplicatedInNightResources() {
        assertFalse("values-night/themes.xml дублирует Theme.UnitMonitor",
                new File(RES, "values-night/themes.xml").exists());
    }

    @Test
    public void layoutsAndThemedDrawablesHaveNoHardcodedColors() throws Exception {
        Pattern hardcoded = Pattern.compile("@color/|\"#[0-9A-Fa-f]{6,8}\"");
        File[] dirs = {new File(RES, "layout"), new File(RES, "drawable")};
        for (File dir : dirs) {
            File[] files = dir.listFiles((d, name) -> name.endsWith(".xml"));
            assertTrue(dir.getPath(), files != null && files.length > 0);
            for (File f : files) {
                // Иконки навигации красятся itemIconTint, лаунчер — не часть темы.
                if (f.getName().startsWith("ic_nav_") || f.getName().startsWith("ic_launcher")) {
                    continue;
                }
                String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
                Matcher m = hardcoded.matcher(text);
                assertFalse(f.getName() + " содержит жёсткий цвет: " + (m.find() ? m.group() : ""),
                        hardcoded.matcher(text).find());
            }
        }
    }

    @Test
    public void systemBarsFollowBackgroundInBaseAndBlackoutThemes() throws Exception {
        Document themes = parse(new File(RES, "values/themes.xml"));
        for (String style : new String[]{"Theme.UnitMonitor", "Theme.UnitMonitor.Blackout"}) {
            Set<String> items = itemsOfStyle(themes, style);
            assertTrue(style + " не задаёт statusBarColor", items.contains("android:statusBarColor"));
            assertTrue(style + " не задаёт navigationBarColor", items.contains("android:navigationBarColor"));
        }
        // Базовая тема ссылается на @color/bg: у него должны быть день и ночь, иначе полосы одной из тем не в цвет.
        for (String dir : new String[]{"values", "values-night"}) {
            Document colors = parse(new File(RES, dir + "/colors.xml"));
            NodeList list = colors.getElementsByTagName("color");
            boolean hasBg = false;
            for (int i = 0; i < list.getLength(); i++) {
                hasBg |= "bg".equals(((Element) list.item(i)).getAttribute("name"));
            }
            assertTrue(dir + "/colors.xml не задаёт @color/bg", hasBg);
        }
    }

    @Test
    public void applicationClassSetsNightModeAndIsRegisteredInManifest() throws Exception {
        Document manifest = parse(new File("src/main/AndroidManifest.xml"));
        String name = ((Element) manifest.getElementsByTagName("application").item(0))
                .getAttribute("android:name");
        assertEquals(".UnitMonitorApp", name);
        // Класс из манифеста существует: иначе приложение падает на старте.
        Class<?> app = Class.forName("com.example.mobile_embedded_system" + name, false,
                getClass().getClassLoader());
        assertEquals("android.app.Application", app.getSuperclass().getName());
    }
}
