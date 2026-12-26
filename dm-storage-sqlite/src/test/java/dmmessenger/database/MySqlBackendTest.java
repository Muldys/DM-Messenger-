package dmmessenger.database;

import org.junit.jupiter.api.Test;

import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.*;

class MySqlBackendTest {
    @Test void loginTimeoutIsLocalAndIndependentOfTheTransportTimeout() throws Exception {
        var source = new MySqlBackend.MysqlTimeoutDataSource(5);
        var other = new MySqlBackend.MysqlTimeoutDataSource(7);
        source.setConnectTimeout(5000);
        assertEquals(5, source.getLoginTimeout());
        source.setLoginTimeout(9);
        assertEquals(9, source.getLoginTimeout());
        assertEquals(7, other.getLoginTimeout());
        assertEquals(5000, source.getConnectTimeout());
        source.setLoginTimeout(0);
        assertEquals(0, source.getLoginTimeout());
        assertThrows(SQLException.class, () -> source.setLoginTimeout(-1));
        assertEquals(0, source.getLoginTimeout());
    }
}
