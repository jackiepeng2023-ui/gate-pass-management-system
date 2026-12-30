package tw.gatepass.config;

import java.time.Clock;
import java.time.Duration;
import java.time.ZoneId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import tw.gatepass.directory.DirectoryService;
import tw.gatepass.erp.BuiltinErpClient;
import tw.gatepass.erp.ErpClient;
import tw.gatepass.erp.HttpErpClient;

@Configuration
@EnableScheduling
public class CoreConfig {

    private static final Logger log = LoggerFactory.getLogger(CoreConfig.class);

    /** 所有業務時間都取自這個時鐘（伺服器時間，FR-09）；測試時可替換。 */
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /** 業務時區：日曆天、單號日期、報表都以此計算。 */
    @Bean
    ZoneId businessZone(AppProperties props) {
        return ZoneId.of(props.timezone());
    }

    @Bean
    ErpClient erpClient(AppProperties props, DirectoryService directory) {
        if (props.erp().isHttp()) {
            HttpErpClient client = new HttpErpClient(props.erp());
            log.info("帳號來源：{}", client.describe());
            return client;
        }
        log.info("帳號來源：內建員工目錄");
        return new BuiltinErpClient(directory);
    }

    /** 單頁應用程式：非 API、非靜態檔的路徑一律回傳 index.html，由前端路由處理。 */
    @Controller
    static class SpaForwardController {

        @GetMapping({"/", "/login", "/dashboard", "/permits/**", "/drafts/**", "/history/**", "/approvals/**",
                "/gate/**", "/paper/**", "/admin/**", "/account/**"})
        ResponseEntity<Resource> index() {
            Resource html = new ClassPathResource("static/index.html");
            if (!html.exists()) {
                return ResponseEntity.notFound().build();
            }
            // index.html 不快取，確保改版後使用者立即拿到新版；帶雜湊檔名的 /assets/** 則長期快取
            return ResponseEntity.ok().cacheControl(CacheControl.noCache()).contentType(MediaType.TEXT_HTML).body(html);
        }
    }

    @Bean
    WebMvcConfigurer staticAssetCaching() {
        return new WebMvcConfigurer() {
            @Override
            public void addResourceHandlers(ResourceHandlerRegistry registry) {
                registry.addResourceHandler("/assets/**")
                        .addResourceLocations("classpath:/static/assets/")
                        .setCacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable());
            }
        };
    }
}
