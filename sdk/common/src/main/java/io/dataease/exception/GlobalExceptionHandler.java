package io.dataease.exception;


import io.dataease.i18n.Translator;
import io.dataease.result.ResultCode;
import io.dataease.result.ResultMessage;
import io.dataease.utils.LogUtil;
import org.apache.commons.lang3.StringUtils;
import org.springframework.validation.ObjectError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class GlobalExceptionHandler {


    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResultMessage MethodArgumentNotValidExceptionHandler(MethodArgumentNotValidException e) {
        ObjectError objectError = e.getBindingResult().getAllErrors().get(0);
        String msg = objectError.getDefaultMessage();
        msg = Translator.get(msg);
        LogUtil.error(msg);
        return new ResultMessage(ResultCode.PARAM_IS_INVALID.code(), sanitizeUserMessage(msg));
    }

    @ExceptionHandler(DEException.class)
    public ResultMessage deExceptionHandler(DEException e) {
        LogUtil.error(e.getMessage(), e);
        return new ResultMessage(e.getCode(), sanitizeUserMessage(e.getMessage()));
    }

    @ExceptionHandler(NullPointerException.class)
    public ResultMessage noUserExceptionHandler(Exception e) {
        String message = e.getMessage();
        LogUtil.error(message, e);
        if (StringUtils.contains(message, "Cannot invoke \"io.dataease.auth.bo.TokenUserBO.getUserId()\" because \"user\" is null")) {
            return new ResultMessage(ResultCode.USER_NOT_LOGGED_IN.code(), ResultCode.USER_NOT_LOGGED_IN.message());
        }
        return new ResultMessage(ResultCode.PARAM_IS_BLANK.code(), sanitizeUserMessage(message));
    }

    @ExceptionHandler(Exception.class)
    public ResultMessage exceptionHandler(Exception e) {
        String message = e.getMessage();
        LogUtil.error(message, e);
        return new ResultMessage(ResultCode.PARAM_IS_BLANK.code(), sanitizeUserMessage(message));
    }

    /** 对外提示中去掉上游产品名与历史路径，避免出现在前端 Toast / 异常弹窗。 */
    static String sanitizeUserMessage(String message) {
        if (StringUtils.isBlank(message)) {
            return message;
        }
        String out = message;
        out = out.replaceAll("(?i)dataease\\s*2\\.0", "ai-metric-studio");
        out = out.replace("/opt/dataease2.0", "/opt/ai-metric-studio");
        out = out.replace("dataease.path.driver", "驱动目录");
        out = out.replace("dataease.path.custom-drivers", "自定义驱动目录");
        out = out.replaceAll("(?i)https?://(?:www\\.)?dataease\\.io\\S*", "产品文档");
        // 仅替换独立产品名，保留 io.dataease 等包名不改写进用户文案
        out = out.replaceAll("(?i)(?<!\\.)\\bdataease\\b", "指标工作室");
        return out;
    }

}
