package tw.gatepass;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/** 出廠放行單電子化作業系統 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class GatepassApplication {

    public static void main(String[] args) {
        SpringApplication.run(GatepassApplication.class, args);
    }
}
