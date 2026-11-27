package ie.capstone.shiproutes;

import ie.capstone.shiproutes.config.AppProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(AppProperties.class)
public class ShipRoutesApplication {

    public static void main(String[] args) {
        SpringApplication.run(ShipRoutesApplication.class, args);
    }
}
