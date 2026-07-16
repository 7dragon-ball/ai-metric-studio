package io.dataease.dataset.utils;

import io.dataease.extensions.datasource.dto.DatasourceSchemaDTO;
import io.dataease.extensions.datasource.dto.DsTypeDTO;
import io.dataease.extensions.datasource.model.SQLObj;
import io.dataease.utils.Md5Utils;
import org.apache.calcite.avatica.util.Quoting;
import org.apache.commons.lang3.StringUtils;

public class TableUtils {

    public static String format = Quoting.BACK_TICK.string + "%s" + Quoting.BACK_TICK.string;

    public static String tableName(String name) {
        return name;
    }

    public static String tmpName(String name) {
        return "tmp_" + name;
    }

    public static String deleteName(String dorisName) {
        return "delete_" + dorisName;
    }

    public static String addName(String dorisName) {
        return "add_" + dorisName;
    }

    public static String fieldName(String dorisName) {
        return "f_" + Md5Utils.md5(dorisName);
    }

    public static String fieldNameShort(String dorisName) {
        return "f_" + Md5Utils.md5(dorisName).substring(8, 24);
    }

    public static String columnName(String fieldName) {
        return "C_" + Md5Utils.md5(fieldName);
    }

    public static String getTableAndAlias(SQLObj sqlObj, DsTypeDTO datasourceType, boolean isCross) {
        String schema = "";
        String prefix = "";
        String suffix = "";
        if (StringUtils.isNotEmpty(sqlObj.getTableSchema())) {
            if (isCross) {
                prefix = "`";
                suffix = "`";
            } else {
                prefix = datasourceType.getPrefix();
                suffix = datasourceType.getSuffix();
            }
            schema = prefix + sqlObj.getTableSchema() + suffix + ".";
        }
        // 平台 PG 表名常为 schema.table；整段加引号会变成 "public.positions" 导致 relation 不存在
        String physicalTable = unwrapSchemaQualifiedName(sqlObj.getTableName());
        return schema + prefix + physicalTable + suffix + " " + sqlObj.getTableAlias();
    }

    public static String tableName2Sql(DatasourceSchemaDTO ds, String tableName) {
        return "SELECT * FROM " + ds.getSchemaAlias() + "." + String.format(format, unwrapSchemaQualifiedName(tableName));
    }

    /**
     * 去掉 schema 前缀：public.positions → positions。
     * Calcite 已绑定 datasource schema，表名再带 schema 会被当成单一标识符。
     */
    public static String unwrapSchemaQualifiedName(String tableName) {
        if (StringUtils.isBlank(tableName) || tableName.startsWith("(")) {
            return tableName;
        }
        int dot = tableName.lastIndexOf('.');
        if (dot <= 0 || dot >= tableName.length() - 1) {
            return tableName;
        }
        return tableName.substring(dot + 1);
    }
}
