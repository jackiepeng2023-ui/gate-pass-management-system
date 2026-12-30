package tw.gatepass.erp;

import java.util.List;
import tw.gatepass.directory.DirectoryService;

/** 以內建員工目錄作為帳號來源（ERP_MODE=builtin）。 */
public class BuiltinErpClient implements ErpClient {

    private final DirectoryService directory;

    public BuiltinErpClient(DirectoryService directory) {
        this.directory = directory;
    }

    @Override
    public AuthResult authenticate(String employeeNo, String password) {
        return directory.verify(employeeNo, password);
    }

    @Override
    public List<Department> departments() {
        return directory.departments();
    }

    @Override
    public List<Employee> employees() {
        return directory.employees();
    }

    @Override
    public void unlock(String employeeNo) {
        directory.unlock(employeeNo);
    }

    @Override
    public String describe() {
        return "內建員工目錄";
    }
}
