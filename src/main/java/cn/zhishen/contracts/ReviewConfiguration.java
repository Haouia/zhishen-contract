package cn.zhishen.contracts;

import org.springframework.context.annotation.Configuration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@Configuration
@EnableConfigurationProperties(ModelSettings.class)
public class ReviewConfiguration {
    public ReviewConfiguration(ModelSettings settings) { settings.validate(); }
}
