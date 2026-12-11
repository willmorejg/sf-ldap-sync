package com.acmeinsurance.directory.service;

import java.util.List;
import java.util.Map;

import com.acmeinsurance.directory.auth.Session;
import com.unboundid.ldap.sdk.LDAPException;

/**
 * Where InsureDirectory's entries live: OpenLDAP ({@link LdapEntryStore}) or Microsoft Entra ID through Microsoft
 * Graph ({@link EntraEntryStore}), chosen by DIRECTORY. Both answer with the same JSON, so the Angular app does not
 * know which one it talks to. Ids are opaque to the app: base64url DNs for LDAP, object IDs for Entra.
 *
 * <p>LDAPException is how the LDAP store reports a refused operation; the Entra store reports one as an unchecked
 * {@link com.acmeinsurance.common.graph.GraphException}. ApiErrors turns either into a status.
 */
public interface EntryStore {

    Map<String, Object> list(String kindId, String q, String parentId) throws LDAPException;

    Map<String, Object> get(String kindId, String id) throws LDAPException;

    List<Map<String, Object>> lookup(String kindIds, String q) throws LDAPException;

    Map<String, Object> create(Session session, String kindId, Map<String, Object> body) throws LDAPException;

    Map<String, Object> update(Session session, String kindId, String id, Map<String, Object> body)
            throws LDAPException;

    Map<String, Object> delete(Session session, String kindId, String id) throws LDAPException;

    Map<String, Object> lock(Session session, String kindId, String id) throws LDAPException;

    Map<String, Object> unlock(Session session, String kindId, String id) throws LDAPException;

    Map<String, Object> resetPassword(Session session, String kindId, String id) throws LDAPException;
}
