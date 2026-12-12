package com.acmeinsurance.directory.service;

import static com.acmeinsurance.common.Constants.PARAM_ID;
import static com.acmeinsurance.common.Constants.PARAM_KIND;
import static com.acmeinsurance.common.Constants.PARAM_KINDS;
import static com.acmeinsurance.common.Constants.PARAM_PARENT;
import static com.acmeinsurance.common.Constants.PARAM_Q;
import static com.acmeinsurance.common.Constants.PROPERTY_SESSION;

import java.util.Collection;
import java.util.List;
import java.util.Map;

import org.apache.camel.Body;
import org.apache.camel.ExchangeProperty;
import org.apache.camel.Header;

import com.acmeinsurance.directory.DirectoryConfig;
import com.acmeinsurance.directory.auth.Session;
import com.acmeinsurance.directory.model.KindDef;
import com.acmeinsurance.directory.model.Kinds;
import com.unboundid.ldap.sdk.LDAPException;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Named;

/**
 * What the API routes call (bean "entries"): binds the request's headers, session and body, and hands each call to
 * the entry store DIRECTORY picks, OpenLDAP or Microsoft Entra ID. Only the chosen store is created.
 */
@ApplicationScoped
@Named("entries")
public class EntryService {

    private final Kinds kinds;
    private final EntryStore store;

    public EntryService(final Kinds kinds, final DirectoryConfig cfg, final Instance<LdapEntryStore> ldap,
                        final Instance<EntraEntryStore> entra) {
        this.kinds = kinds;
        this.store = cfg.backend() == DirectoryConfig.Backend.ENTRA ? entra.get() : ldap.get();
    }

    public Collection<KindDef> kinds() {
        return kinds.all();
    }

    public Map<String, Object> list(@Header(PARAM_KIND) final String kindId, @Header(PARAM_Q) final String q,
                                    @Header(PARAM_PARENT) final String parentId) throws LDAPException {
        return store.list(kindId, q, parentId);
    }

    public Map<String, Object> get(@Header(PARAM_KIND) final String kindId, @Header(PARAM_ID) final String id)
            throws LDAPException {
        return store.get(kindId, id);
    }

    public List<Map<String, Object>> lookup(@Header(PARAM_KINDS) final String kindIds, @Header(PARAM_Q) final String q)
            throws LDAPException {
        return store.lookup(kindIds, q);
    }

    public Map<String, Object> create(@ExchangeProperty(PROPERTY_SESSION) final Session session,
                                      @Header(PARAM_KIND) final String kindId, @Body final Map<String, Object> body)
            throws LDAPException {
        return store.create(session, kindId, body);
    }

    public Map<String, Object> update(@ExchangeProperty(PROPERTY_SESSION) final Session session,
                                      @Header(PARAM_KIND) final String kindId, @Header(PARAM_ID) final String id,
                                      @Body final Map<String, Object> body) throws LDAPException {
        return store.update(session, kindId, id, body);
    }

    public Map<String, Object> delete(@ExchangeProperty(PROPERTY_SESSION) final Session session,
                                      @Header(PARAM_KIND) final String kindId, @Header(PARAM_ID) final String id)
            throws LDAPException {
        return store.delete(session, kindId, id);
    }

    public Map<String, Object> lock(@ExchangeProperty(PROPERTY_SESSION) final Session session,
                                    @Header(PARAM_KIND) final String kindId, @Header(PARAM_ID) final String id)
            throws LDAPException {
        return store.lock(session, kindId, id);
    }

    public Map<String, Object> unlock(@ExchangeProperty(PROPERTY_SESSION) final Session session,
                                      @Header(PARAM_KIND) final String kindId, @Header(PARAM_ID) final String id)
            throws LDAPException {
        return store.unlock(session, kindId, id);
    }

    public Map<String, Object> resetPassword(@ExchangeProperty(PROPERTY_SESSION) final Session session,
                                             @Header(PARAM_KIND) final String kindId, @Header(PARAM_ID) final String id)
            throws LDAPException {
        return store.resetPassword(session, kindId, id);
    }
}
