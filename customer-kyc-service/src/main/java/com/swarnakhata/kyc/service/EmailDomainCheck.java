package com.swarnakhata.kyc.service;

import javax.naming.NameNotFoundException;
import javax.naming.directory.Attribute;
import javax.naming.directory.Attributes;
import javax.naming.directory.InitialDirContext;
import java.util.Hashtable;

/**
 * Checks that the part after the @ can receive mail at all (it has MX or A records).
 * Only a definite "this domain does not exist" counts as invalid; if DNS cannot be reached
 * we do not block the person (the e-mailed code is the real proof anyway).
 */
public final class EmailDomainCheck {

    private EmailDomainCheck() {}

    public static boolean domainCanReceiveMail(String email) {
        int at = email.lastIndexOf('@');
        if (at < 1 || at == email.length() - 1) return false;
        String domain = email.substring(at + 1);
        Hashtable<String, String> env = new Hashtable<>();
        env.put("java.naming.factory.initial", "com.sun.jndi.dns.DnsContextFactory");
        env.put("com.sun.jndi.dns.timeout.initial", "3000");
        env.put("com.sun.jndi.dns.timeout.retries", "1");
        try {
            InitialDirContext ctx = new InitialDirContext(env);
            try {
                Attributes a = ctx.getAttributes(domain, new String[]{"MX", "A", "AAAA"});
                for (String type : new String[]{"MX", "A", "AAAA"}) {
                    Attribute attr = a.get(type);
                    if (attr != null && attr.size() > 0) return true;
                }
                return false;
            } finally {
                ctx.close();
            }
        } catch (NameNotFoundException e) {
            return false;
        } catch (Exception e) {
            return true; // DNS trouble: do not block
        }
    }
}
