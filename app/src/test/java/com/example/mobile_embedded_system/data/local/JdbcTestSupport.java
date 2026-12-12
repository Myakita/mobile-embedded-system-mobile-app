package com.example.mobile_embedded_system.data.local;

import androidx.sqlite.db.SupportSQLiteDatabase;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Общие приёмы тестов на настоящей SQLite (sqlite-jdbc): Migration получает прокси SupportSQLiteDatabase,
 * а запросы Room с именованными параметрами исполняются теми же текстами, что лежат в аннотациях.
 */
final class JdbcTestSupport {

    private static final Pattern NAMED_PARAM = Pattern.compile(":([A-Za-z_][A-Za-z0-9_]*)");

    private JdbcTestSupport() {
    }

    /** SupportSQLiteDatabase, у которого работает только execSQL: этого хватает миграциям. */
    static SupportSQLiteDatabase asSupportDb(Connection conn) {
        return (SupportSQLiteDatabase) Proxy.newProxyInstance(
                JdbcTestSupport.class.getClassLoader(), new Class<?>[]{SupportSQLiteDatabase.class},
                (proxy, method, args) -> {
                    if ("execSQL".equals(method.getName())) {
                        try (Statement st = conn.createStatement()) {
                            st.execute((String) args[0]);
                        }
                    }
                    return null;
                });
    }

    /** Подставляет именованные параметры (:name) по порядку появления; повтор имени допустим. */
    static PreparedStatement prepare(Connection conn, String namedSql, Map<String, Object> params) throws SQLException {
        List<String> order = new ArrayList<>();
        Matcher m = NAMED_PARAM.matcher(namedSql);
        while (m.find()) {
            order.add(m.group(1));
        }
        PreparedStatement ps = conn.prepareStatement(NAMED_PARAM.matcher(namedSql).replaceAll("?"));
        for (int i = 0; i < order.size(); i++) {
            String name = order.get(i);
            if (!params.containsKey(name)) {
                throw new IllegalArgumentException("нет значения параметра :" + name);
            }
            ps.setObject(i + 1, params.get(name));
        }
        return ps;
    }

    static Map<String, Object> params(Object... namesAndValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            map.put((String) namesAndValues[i], namesAndValues[i + 1]);
        }
        return map;
    }

    /** Колонки таблицы по PRAGMA table_info: имя -> {тип, notnull, pk}. */
    static Map<String, String[]> columns(Connection conn, String table) throws SQLException {
        Map<String, String[]> result = new LinkedHashMap<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rs.next()) {
                result.put(rs.getString("name"), new String[]{
                        rs.getString("type"), String.valueOf(rs.getInt("notnull")), String.valueOf(rs.getInt("pk"))});
            }
        }
        return result;
    }

    /** Число сохраняемых полей сущности Room: публичные нестатические поля. */
    static int persistedFieldCount(Class<?> entity) {
        int count = 0;
        for (Field f : entity.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) && Modifier.isPublic(f.getModifiers())) {
                count++;
            }
        }
        return count;
    }
}
