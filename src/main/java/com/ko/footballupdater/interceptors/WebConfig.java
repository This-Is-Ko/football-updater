package com.ko.footballupdater.interceptors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import com.ko.footballupdater.configuration.ImageGeneratorProperties;
import com.ko.footballupdater.services.AmazonS3Service;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import java.nio.file.Paths;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Arrays;

@Component
public class WebConfig implements WebMvcConfigurer {
    @Autowired
    ValidateHeaderSecretInterceptor validateHeaderSecretInterceptor;

    // Optional so web slice tests without the image generator config still start
    @Autowired(required = false)
    ImageGeneratorProperties imageGeneratorProperties;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(validateHeaderSecretInterceptor).addPathPatterns("/api/**");
    }

    /**
     * Serve generated images from the output folder (behind the dashboard login), used when S3 is disabled.
     */
    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        if (imageGeneratorProperties != null && imageGeneratorProperties.getOutputPath() != null) {
            String location = Paths.get(imageGeneratorProperties.getOutputPath()).toAbsolutePath().toUri().toString();
            registry.addResourceHandler(AmazonS3Service.LOCAL_IMAGES_PATH + "**")
                    .addResourceLocations(location.endsWith("/") ? location : location + "/");
        }
    }
}