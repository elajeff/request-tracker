package dev.elajeff.requesttracker.security;

import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

@Component
public class CurrentAccount {
    static final String REQUEST_ATTRIBUTE = CurrentAccount.class.getName();

    // The API filter has already loaded and checked the account of every signed-in request.
    public Account required() {
        return (Account) RequestContextHolder.currentRequestAttributes()
                .getAttribute(REQUEST_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
    }
}
