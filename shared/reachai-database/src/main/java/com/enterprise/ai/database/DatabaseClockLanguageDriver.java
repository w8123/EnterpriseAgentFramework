package com.enterprise.ai.database;

import org.apache.ibatis.mapping.SqlSource;
import org.apache.ibatis.scripting.xmltags.XMLLanguageDriver;
import org.apache.ibatis.session.Configuration;

/** Resolve the fixed server UTC expression at mapper load, before parameters are bound. */
public final class DatabaseClockLanguageDriver extends XMLLanguageDriver {
    @Override
    public SqlSource createSqlSource(Configuration configuration, String script, Class<?> parameterType) {
        if ("dm".equals(configuration.getDatabaseId())) {
            script = script.replace("UTC_TIMESTAMP(6)", "SYS_EXTRACT_UTC(SYSTIMESTAMP)");
        }
        return super.createSqlSource(configuration, script, parameterType);
    }
}
