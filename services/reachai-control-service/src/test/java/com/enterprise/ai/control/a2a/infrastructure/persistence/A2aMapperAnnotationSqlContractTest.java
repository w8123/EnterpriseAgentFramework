package com.enterprise.ai.control.a2a.infrastructure.persistence;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.io.ResolverUtil;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class A2aMapperAnnotationSqlContractTest {

    private static final String PERSISTENCE_PACKAGE =
            "com.enterprise.ai.control.a2a.infrastructure.persistence";

    @Test
    void staticAnnotationSqlMustNotLeakXmlEntitiesToTheDatabase() {
        ResolverUtil<Class<?>> resolver = new ResolverUtil<>();
        resolver.find(new ResolverUtil.AnnotatedWith(Mapper.class), PERSISTENCE_PACKAGE);

        assertThat(resolver.getClasses()).isNotEmpty();
        resolver.getClasses().stream()
                .flatMap(mapper -> Arrays.stream(mapper.getDeclaredMethods()))
                .flatMap(this::annotationSql)
                .filter(sql -> !sql.stripLeading().startsWith("<script>"))
                .forEach(sql -> assertThat(sql)
                        .as("Static MyBatis annotation SQL must use SQL operators, not XML entities")
                        .doesNotContain("&lt;", "&gt;", "&amp;"));
    }

    @Test
    void resumingPublicationPersistsTheClearedSuspensionTime() throws NoSuchFieldException {
        var suspendedAt = A2aPublicationEntity.class.getDeclaredField("suspendedAt");
        assertThat(suspendedAt.getAnnotation(TableField.class).updateStrategy()).isEqualTo(FieldStrategy.ALWAYS);
    }

    @Test
    void inspectsBothRateLimitInsertDialects() {
        var mapper = com.enterprise.ai.control.a2a.infrastructure.persistence.A2aRateLimitMapper.class;
        assertThat(Arrays.stream(mapper.getDeclaredMethods()).filter(method -> method.getName().equals("increment"))
                .flatMap(this::annotationSql).toList()).hasSize(2);
    }

    private Stream<String> annotationSql(Method method) {
        return Stream.of(
                Arrays.stream(method.getAnnotationsByType(Select.class)).map(Select::value),
                Arrays.stream(method.getAnnotationsByType(Insert.class)).map(Insert::value),
                Arrays.stream(method.getAnnotationsByType(Update.class)).map(Update::value),
                Arrays.stream(method.getAnnotationsByType(Delete.class)).map(Delete::value))
                .flatMap(stream -> stream).map(lines -> String.join(" ", lines));
    }
}
