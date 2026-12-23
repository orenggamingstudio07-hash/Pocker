package com.poker;

import com.poker.config.BuyInLimitProperties;
import com.poker.config.DotEnvLoader;
import com.poker.config.GeoProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties({GeoProperties.class, BuyInLimitProperties.class})
public class PokerBackendApplication {

	public static void main(String[] args) {
		DotEnvLoader.load();
		SpringApplication.run(PokerBackendApplication.class, args);
	}

}
