package org.limesurvey.client.db;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import java.util.ArrayList;
import java.util.Arrays;


public class TestDBConfig {
    /* test the DBConfig Class */;

    /* env variables are required for normal DB config fromEnvironment factory so we
    have the test specific defaultConfig and just pass a password.  The password is not important, this test just needs a config */
    String pass1 = "P@ss\\w0rd!#$%^&*()[]{}<>?/~`|;:'\"";
    String pass2 = "EasyPasswordWithoutSpecialChars";
    String goodUrl = "jdbc:postgresql://localhost/mydb";
    DbConfig db = DbConfig.defaultConfig(pass1);
    @Test
    void testDBConfigPassword() {
        assertEquals(pass1, db.password());
        DbConfig db2 = DbConfig.defaultConfig(pass2);
        assertEquals(pass2, db2.password());
    }

    @Test
    void testDBConfigUser() {
        assertEquals("scio_limesurvey", db.user());
    }
    @Test
    void testDBConfigUrl() {
        assertEquals(goodUrl, db.url());
    }

    @Test
    void testDBConfigToString() {
        String result = db.toString();
        assertTrue(result.contains(goodUrl));
        assertTrue(result.contains("scio_limesurvey"));
        assertFalse(result.contains(pass1));
    }

    @Test
    void testDBConfigFromEnvironment() {
        /* NB this test may fail if env vars are not set in pom.xml or in the terminal when calling mvn
        for testrunner for java, set env vars in java.test.config
        */
        DbConfig envDb = DbConfig.fromEnvironment();
        assertNotNull(envDb);
        assertEquals("scio_limesurvey", envDb.user());
        assertEquals(goodUrl, envDb.url());
        assertEquals("someStringPassword", envDb.password());
    }

    @Test 
    void TestDbConfigBadURL() {

        assertThrows(IllegalArgumentException.class,
                () -> DbConfig.defaultConfig("somenonsense:urllike://localhost/database", "pass"));
    }
    
    @Test 
    void TestDbConfigBadPassword() {

        ArrayList<String> brokenpasswds = new ArrayList<String>(Arrays.asList(null, ""));
           
        /* overloaded methods need tests for each pattern */
        brokenpasswds.forEach(p -> {
            
                assertThrows(IllegalArgumentException.class,
                () -> DbConfig.defaultConfig(goodUrl, p));
               
                assertThrows(IllegalArgumentException.class, 
                        () -> DbConfig.defaultConfig(goodUrl, "scio_limesurvey", p));
               
                assertThrows(IllegalArgumentException.class, 
                    () -> DbConfig.defaultConfig(goodUrl, "scio_limesurvey", p));
        });
    }
}
