package org.limesurvey.client.db;

import java.io.Console;
import java.util.Arrays;

/** Postgres connection settings taken from the environment; the password is never logged. */
public final class DbConfig {
    private final String url;
    private final String user;
    private final String password;

    private DbConfig(String url, String user, String password) {
        this.url = url;
        this.user = user;
        this.password = password;
    }

    /* break these out to functions to help with unit testing without the env complications*/

    private static void validateUrl(String url) {
        if (!url.startsWith("jdbc:postgresql:")) {
            throw new IllegalArgumentException("PG_URL must be a jdbc:postgresql: URL");
        }
        if (url.matches("(?i).*[?&;](password|user)=.*")) {
            throw new IllegalArgumentException("Do not put credentials in PG_URL; use PG_USER and PG_PASSWORD");
        }
    }

    private static void validatePassword(String password) {
        if (password == null || password.length() == 0) {
            throw new IllegalArgumentException("Postgres password is required");
        }
    }

        /* overloads     */
        public static DbConfig defaultConfig(String password) {
        validatePassword(password);
        return new DbConfig("jdbc:postgresql://localhost/mydb", "scio_limesurvey", password);
    }

    public static DbConfig defaultConfig(String url, String password) {
        validateUrl(url);
        validatePassword(password);
        return new DbConfig(url, "scio_limesurvey", password);
    }

    public static DbConfig defaultConfig(String url, String user, String password) {
        validateUrl(url);
        validatePassword(password);
        return new DbConfig(url, user, password);
    }

    public static DbConfig fromEnvironment() {
        String url = required("PG_URL");
        validateUrl(url);
        String user = required("PG_USER");
        String password = System.getenv("PG_PASSWORD");
        if (password == null || password.isEmpty()) {
            Console console = System.console();
            if (console == null) {
                throw new IllegalArgumentException("Set PG_PASSWORD or run in a terminal to enter it securely");
            }
            char[] entered = console.readPassword("Postgres password: ");
            password = new String(entered);
            validatePassword(password);
            
            Arrays.fill(entered, '\0');
        }
        return new DbConfig(url, user, password);
    }

    public String url() {
        return url;
    }

    public String user() {
        return user;
    }

    public String password() {
        return password;
    }

    @Override
    public String toString() {
        return "DbConfig[url=" + url + ", user=" + user + "]";
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isEmpty()) {
            if (name.equals("PG_URL"))
                return "jdbc:postgresql://localhost/mydb";
            if (name.equals("PG_USER"))
                return "scio_limesurvey";
            
            throw new IllegalArgumentException("Set " + name);
        }
        return value;
    }
}
