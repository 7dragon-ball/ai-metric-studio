package io.dataease.fork.security;

import io.dataease.fork.context.DataPermissionContext;
import io.dataease.fork.context.ForkRequestContext;
import io.dataease.fork.context.ForkUserContext;
import io.dataease.fork.context.ForkUserContext.Context;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;
import org.apache.commons.lang3.StringUtils;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.Parenthesis;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.ExpressionList;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.update.Update;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Plugin;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.reflection.MetaObject;
import org.apache.ibatis.reflection.SystemMetaObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * MyBatis 拦截器：对 core_dataset_group 注入行级数据权限。
 * 条件：create_by IN (source) OR id IN (resource)
 */
@Component
@Intercepts({
    @Signature(type = StatementHandler.class, method = "prepare", args = {Connection.class, Integer.class})
})
public class DataPermissionInterceptor implements Interceptor {

    private static final Logger log = LoggerFactory.getLogger(DataPermissionInterceptor.class);

    private static final Set<String> PERMISSION_TABLES =
            Collections.unmodifiableSet(Set.of("core_dataset_group"));

    @Override
    public Object intercept(Invocation invocation) throws Throwable {
        if (DataPermissionContext.isFilterDisabled()) {
            return invocation.proceed();
        }
        Context ctx = ForkUserContext.get();
        if (ctx == null) {
            if (ForkRequestContext.isAuthenticated()) {
                log.warn("Permission context missing for authenticated request, denying SQL");
                throw new SQLException("Data permission context missing");
            }
            return invocation.proceed();
        }
        if (ctx.isAll) {
            return invocation.proceed();
        }

        StatementHandler handler = unwrapStatementHandler((StatementHandler) invocation.getTarget());
        BoundSql boundSql = getBoundSql(handler);
        String originalSql = boundSql.getSql().trim();
        String upperSql = originalSql.toUpperCase();

        try {
            if (upperSql.startsWith("SELECT")) {
                applySelectFilter(handler, originalSql, ctx);
            } else if (upperSql.startsWith("UPDATE")) {
                applyUpdateFilter(handler, originalSql, ctx);
            } else if (upperSql.startsWith("DELETE")) {
                applyDeleteFilter(handler, originalSql, ctx);
            }
        } catch (Exception ex) {
            log.error("Failed to apply permission filter, denying query. sql={}", originalSql, ex);
            throw new SQLException("Data permission filter failed", ex);
        }

        return invocation.proceed();
    }

    private void applySelectFilter(StatementHandler handler, String originalSql, Context ctx) throws Exception {
        Select select = (Select) CCJSqlParserUtil.parse(originalSql);
        PlainSelect plain = (PlainSelect) select.getSelectBody();
        String tableName = extractTableName(plain);
        if (tableName == null || !PERMISSION_TABLES.contains(tableName.toLowerCase())) {
            return;
        }

        Table columnTable = resolveColumnTable(plain);
        Expression permissionExpr = buildPermissionExpression(ctx, columnTable);
        mergeWhere(plain::getWhere, plain::setWhere, permissionExpr);
        setBoundSqlSql(handler, select.toString());
        log.debug("Permission filter applied to SELECT table={}", tableName);
    }

    private void applyUpdateFilter(StatementHandler handler, String originalSql, Context ctx) throws Exception {
        Update update = (Update) CCJSqlParserUtil.parse(originalSql);
        String tableName = update.getTable() != null ? update.getTable().getName() : null;
        if (tableName == null || !PERMISSION_TABLES.contains(tableName.toLowerCase())) {
            return;
        }

        Table columnTable = resolveColumnTable(update.getTable());
        Expression permissionExpr = buildPermissionExpression(ctx, columnTable);
        mergeWhere(update::getWhere, update::setWhere, permissionExpr);
        setBoundSqlSql(handler, update.toString());
        log.debug("Permission filter applied to UPDATE table={}", tableName);
    }

    private void applyDeleteFilter(StatementHandler handler, String originalSql, Context ctx) throws Exception {
        Delete delete = (Delete) CCJSqlParserUtil.parse(originalSql);
        String tableName = delete.getTable() != null ? delete.getTable().getName() : null;
        if (tableName == null || !PERMISSION_TABLES.contains(tableName.toLowerCase())) {
            return;
        }

        Table columnTable = resolveColumnTable(delete.getTable());
        Expression permissionExpr = buildPermissionExpression(ctx, columnTable);
        mergeWhere(delete::getWhere, delete::setWhere, permissionExpr);
        setBoundSqlSql(handler, delete.toString());
        log.debug("Permission filter applied to DELETE table={}", tableName);
    }

    private void mergeWhere(
            java.util.function.Supplier<Expression> getter,
            java.util.function.Consumer<Expression> setter,
            Expression permissionExpr) {
        // OR 优先级低于 AND：必须加括号，否则变成 (原条件 AND create_by IN) OR id IN
        Expression wrapped = new Parenthesis(permissionExpr);
        Expression existingWhere = getter.get();
        if (existingWhere != null) {
            setter.accept(new AndExpression(existingWhere, wrapped));
        } else {
            setter.accept(wrapped);
        }
    }

    private StatementHandler unwrapStatementHandler(StatementHandler target) {
        MetaObject metaObject = SystemMetaObject.forObject(target);
        while (metaObject.hasGetter("h")) {
            Object value = metaObject.getValue("h");
            if (value instanceof StatementHandler statementHandler) {
                target = statementHandler;
                metaObject = SystemMetaObject.forObject(target);
            } else {
                break;
            }
        }
        return target;
    }

    private BoundSql getBoundSql(StatementHandler handler) {
        MetaObject metaObject = SystemMetaObject.forObject(handler);
        if (metaObject.hasGetter("delegate.boundSql")) {
            return (BoundSql) metaObject.getValue("delegate.boundSql");
        }
        return (BoundSql) metaObject.getValue("boundSql");
    }

    private void setBoundSqlSql(StatementHandler handler, String sql) {
        MetaObject metaObject = SystemMetaObject.forObject(handler);
        if (metaObject.hasGetter("delegate.boundSql")) {
            metaObject.setValue("delegate.boundSql.sql", sql);
        } else {
            metaObject.setValue("boundSql.sql", sql);
        }
    }

    private String extractTableName(PlainSelect plain) {
        if (plain.getFromItem() instanceof Table table) {
            return table.getName();
        }
        log.warn("SQL uses non-table FROM item, permission filter skipped");
        return null;
    }

    private Expression buildPermissionExpression(Context ctx, Table columnTable) {
        if (columnTable == null) {
            columnTable = new Table("unknown");
        }

        Set<String> source = new HashSet<>(ctx.source);
        Set<String> resource = new HashSet<>(ctx.resource);

        if (source.isEmpty() && resource.isEmpty()) {
            if (ctx.username != null && !ctx.username.isEmpty()) {
                log.debug("User {} has empty platform permission, fallback to self only", ctx.username);
                source.add(ctx.username);
            } else {
                log.warn("User has empty permission set and no username, blocking all data");
                return denyAllExpression();
            }
        }

        Expression result = null;

        if (!source.isEmpty()) {
            Column creatorCol = new Column(columnTable, "create_by");
            ExpressionList<StringValue> sourceExprs = new ExpressionList<>(
                    source.stream().map(StringValue::new).collect(Collectors.toList()));
            result = new InExpression(creatorCol, new ParenthesedExpressionList<>(sourceExprs));
        }

        if (!resource.isEmpty()) {
            Column idCol = new Column(columnTable, "id");
            // core_dataset_group.id 是 BIGINT：必须用 LongValue，字符串 IN 会触发 PG
            // "operator does not exist: bigint = character varying" → MyBatisSystemException
            List<LongValue> resourceValues = new ArrayList<>();
            for (String raw : resource) {
                if (StringUtils.isBlank(raw)) {
                    continue;
                }
                try {
                    resourceValues.add(new LongValue(Long.parseLong(raw.trim())));
                } catch (NumberFormatException ex) {
                    log.warn("Skip non-numeric dataset id in permission filter: {}", raw);
                }
            }
            if (!resourceValues.isEmpty()) {
                ExpressionList<LongValue> resourceExprs = new ExpressionList<>(resourceValues);
                InExpression resourceFilter =
                        new InExpression(idCol, new ParenthesedExpressionList<>(resourceExprs));

                if (result == null) {
                    result = resourceFilter;
                } else {
                    result = new OrExpression(result, resourceFilter);
                }
            }
        }

        return result != null ? result : denyAllExpression();
    }

    private Expression denyAllExpression() {
        return new EqualsTo(new LongValue(1), new LongValue(0));
    }

    private Table resolveColumnTable(PlainSelect plain) {
        if (!(plain.getFromItem() instanceof Table table)) {
            return null;
        }
        return resolveColumnTable(table);
    }

    private Table resolveColumnTable(Table from) {
        if (from == null) {
            return null;
        }
        if (from.getAlias() != null) {
            return new Table(from.getAlias().getName());
        }
        return new Table(from.getName());
    }

    @Override
    public Object plugin(Object target) {
        return Plugin.wrap(target, this);
    }

    @Override
    public void setProperties(Properties properties) {
    }
}
