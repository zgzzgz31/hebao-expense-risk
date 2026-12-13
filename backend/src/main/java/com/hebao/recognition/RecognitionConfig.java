package com.hebao.recognition;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

@Configuration
@EnableConfigurationProperties(RecognitionProperties.class)
public class RecognitionConfig {

    @Bean
    public PdfDigitalInvoiceParser pdfDigitalInvoiceParser() {
        return new PdfDigitalInvoiceParser();
    }

    @Bean
    public HybridInvoiceExtractor invoiceExtractor(
            RecognitionProperties properties,
            PdfDigitalInvoiceParser pdfDigitalInvoiceParser
    ) {
        OpenAiInvoiceExtractor openAi = new OpenAiInvoiceExtractor(properties, RestClient.builder(), pdfDigitalInvoiceParser);
        FakeInvoiceExtractor fake = new FakeInvoiceExtractor();
        return new HybridInvoiceExtractor(properties, pdfDigitalInvoiceParser, openAi, fake);
    }
}
