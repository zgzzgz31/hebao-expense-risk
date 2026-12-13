package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;

public class V2__SeedUsers extends BaseJavaMigration {

    @Override
    public void migrate(Context context) throws Exception {
        String passwordHash = new BCryptPasswordEncoder().encode("Test123456");
        insert(context, "admin", passwordHash, "管理员", "ADMIN", 1L, null);
        insert(context, "finance", passwordHash, "财务", "FINANCE", 2L, null);
        long directorId = insert(context, "director", passwordHash, "总监", "MANAGER", 1L, null);
        long managerId = insert(context, "manager", passwordHash, "主管", "MANAGER", 3L, directorId);
        insert(context, "employee", passwordHash, "员工", "EMPLOYEE", 3L, managerId);
    }

    private long insert(
            Context context,
            String username,
            String passwordHash,
            String displayName,
            String role,
            long departmentId,
            Long managerId
    ) throws Exception {
        String sql = """
                INSERT INTO app_user
                    (username, password_hash, display_name, role, department_id, manager_id, enabled)
                VALUES (?, ?, ?, ?, ?, ?, 1)
                """;
        try (PreparedStatement statement = context.getConnection()
                .prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            statement.setString(1, username);
            statement.setString(2, passwordHash);
            statement.setString(3, displayName);
            statement.setString(4, role);
            statement.setLong(5, departmentId);
            if (managerId == null) {
                statement.setObject(6, null);
            } else {
                statement.setLong(6, managerId);
            }
            statement.executeUpdate();
            try (ResultSet keys = statement.getGeneratedKeys()) {
                if (!keys.next()) {
                    throw new IllegalStateException("插入用户失败: " + username);
                }
                return keys.getLong(1);
            }
        }
    }
}
