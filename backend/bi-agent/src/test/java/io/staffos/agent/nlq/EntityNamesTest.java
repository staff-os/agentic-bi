package io.staffos.agent.nlq;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 企业名称、地区和等级的简称。对应多个取值时必须全部列出。 */
class EntityNamesTest {
    private static final EntityNames COMPANIES =
            new EntityNames(
                    "服务商名称", List.of("安捷机电工程有限公司", "安捷消防科技有限公司", "上海华兴建材有限公司", "恒通电梯股份有限公司"));

    @Test
    void aSharedBrandListsEveryCompany() {
        assertThat(COMPANIES.shortened("安捷")).containsExactlyInAnyOrder("安捷机电工程有限公司", "安捷消防科技有限公司");
        assertThat(COMPANIES.shortened("华兴")).containsExactly("上海华兴建材有限公司");
        assertThat(COMPANIES.shortened("恒通电梯")).containsExactly("恒通电梯股份有限公司");
        assertThat(COMPANIES.shortened("有限公司")).isEmpty();
    }

    @Test
    void placesAndLevels() {
        assertThat(new EntityNames("所在省份", List.of("广东省", "浙江省")).shortened("广东"))
                .containsExactly("广东省");
        assertThat(new EntityNames("客户等级", List.of("A", "B")).shortened("A级")).containsExactly("A");
        assertThat(EntityNames.place("上海")).isTrue();
        assertThat(EntityNames.place("华兴")).isFalse();
    }
}
