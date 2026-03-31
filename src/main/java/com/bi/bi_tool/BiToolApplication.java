package com.bi.bi_tool;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class BiToolApplication {

	static {
		// Oracle DB US7ASCII 환경에서 원본 바이트를 보존하기 위한 설정
		System.setProperty("oracle.jdbc.defaultNChar", "false");
		System.setProperty("oracle.jdbc.convertUnicodeChars", "false");
	}

	public static void main(String[] args) {
		SpringApplication.run(BiToolApplication.class, args);
	}

}
