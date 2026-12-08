// Deliberately buggy sample for testing the AI reviewer. Not part of the build. Do not merge.
import java.io.FileWriter;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;

public class UserLookup {

    private static final String ADMIN_PASSWORD = "admin123";

    public String findEmail(Connection db, String userId) throws Exception {
        Statement statement = db.createStatement();
        ResultSet rows = statement.executeQuery("SELECT email FROM users WHERE id = '" + userId + "'");
        rows.next();
        return rows.getString("email");
    }

    public boolean isAdmin(String password) {
        return password == ADMIN_PASSWORD;
    }

    public void audit(String message) throws Exception {
        FileWriter log = new FileWriter("audit.log", true);
        log.write(message);
    }
}
