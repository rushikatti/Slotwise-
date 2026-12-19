package com.slotwise;

import org.junit.jupiter.api.Test;
import com.slotwise.TestcontainersConfig;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@Import(TestcontainersConfig.class)
@SpringBootTest
class SlotwiseApplicationTests {

	@Test
	void contextLoads() {
	}

}
