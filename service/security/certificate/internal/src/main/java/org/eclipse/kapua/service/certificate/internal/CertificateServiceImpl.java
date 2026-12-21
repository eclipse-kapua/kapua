/*******************************************************************************
 * Copyright (c) 2017, 2026 Eurotech and/or its affiliates and others
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *     Eurotech - initial API and implementation
 *******************************************************************************/
package org.eclipse.kapua.service.certificate.internal;

import java.security.PrivateKey;
import java.security.Signature;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.inject.Inject;
import javax.inject.Singleton;

import org.eclipse.kapua.KapuaEntityNotFoundException;
import org.eclipse.kapua.KapuaException;
import org.eclipse.kapua.commons.model.domains.Domains;
import org.eclipse.kapua.commons.util.ArgumentValidator;
import org.eclipse.kapua.commons.util.KapuaFileUtils;
import org.eclipse.kapua.model.config.metatype.EmptyTocd;
import org.eclipse.kapua.model.config.metatype.KapuaTocd;
import org.eclipse.kapua.model.domain.Actions;
import org.eclipse.kapua.model.id.KapuaId;
import org.eclipse.kapua.model.query.KapuaQuery;
import org.eclipse.kapua.service.authorization.AuthorizationService;
import org.eclipse.kapua.service.authorization.permission.PermissionFactory;
import org.eclipse.kapua.service.certificate.Certificate;
import org.eclipse.kapua.service.certificate.CertificateCreator;
import org.eclipse.kapua.service.certificate.CertificateFactory;
import org.eclipse.kapua.service.certificate.CertificateGenerator;
import org.eclipse.kapua.service.certificate.CertificateListResult;
import org.eclipse.kapua.service.certificate.CertificateService;
import org.eclipse.kapua.service.certificate.CertificateUsage;
import org.eclipse.kapua.service.certificate.KeyUsage;
import org.eclipse.kapua.service.certificate.KeyUsageSetting;
import org.eclipse.kapua.service.certificate.exception.KapuaCertificateErrorCodes;
import org.eclipse.kapua.service.certificate.exception.KapuaCertificateException;
import org.eclipse.kapua.service.certificate.internal.setting.KapuaCertificateSetting;
import org.eclipse.kapua.service.certificate.internal.setting.KapuaCertificateSettingKeys;
import org.eclipse.kapua.service.certificate.util.CertificateUtils;

import com.google.common.base.Strings;
import com.google.common.collect.Sets;

@Singleton
public class CertificateServiceImpl implements CertificateService {

    private final AuthorizationService authorizationService;
    private final PermissionFactory permissionFactory;
    private final CertificateFactory certificateFactory;
    private final KapuaCertificateSetting kapuaCertificateSetting;
    private final KapuaTocd emptyTocd;
    private final Certificate jwtCertificate;

    @Inject
    public CertificateServiceImpl(
        AuthorizationService authorizationService,
        PermissionFactory permissionFactory,
        CertificateFactory certificateFactory,
        KapuaCertificateSetting kapuaCertificateSetting
    ) throws KapuaException {
        this.authorizationService = authorizationService;
        this.permissionFactory = permissionFactory;
        this.certificateFactory = certificateFactory;
        this.kapuaCertificateSetting = kapuaCertificateSetting;
        this.emptyTocd = new EmptyTocd(CertificateService.class.getName(), CertificateService.class.getSimpleName());
        this.jwtCertificate = initDefaultJwtCertificate();
    }

    @Override
    public Certificate create(CertificateCreator creator) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Certificate find(KapuaId scopeId, KapuaId certificateId) throws KapuaException {
        //
        // ArgumentValidation
        ArgumentValidator.notNull(certificateId, "certificateId");

        //
        // Check Access
        authorizationService.checkPermission(permissionFactory.newPermission(Domains.CERTIFICATE, Actions.read, scopeId));

        //
        // Return certificate
        return KapuaId.ONE.equals(scopeId) && KapuaId.ONE.equals(certificateId) ? jwtCertificate : null;
    }

    @Override
    public Certificate findByName(String name) throws KapuaException {
        //
        // ArgumentValidation
        ArgumentValidator.notEmptyOrNull(name, "name");

        //
        // Find by name
        Certificate matchedCertificate = jwtCertificate.getName().equals(name) ? jwtCertificate : null;

        //
        // Check Access
        if (matchedCertificate != null) {
            authorizationService.checkPermission(permissionFactory.newPermission(Domains.CERTIFICATE, Actions.read, matchedCertificate.getScopeId()));
        }

        //
        // Return certificate
        return matchedCertificate;
    }

    @Override
    public List<Certificate> findAncestorsCertificates(KapuaId scopeId, CertificateUsage usage) {
        throw new UnsupportedOperationException();
    }

    @Override
    public CertificateListResult query(KapuaQuery query) throws KapuaException {
        //
        // Argument Validation
        ArgumentValidator.notNull(query, "query");

        //
        // Check Access
        authorizationService.checkPermission(permissionFactory.newPermission(Domains.CERTIFICATE, Actions.read, query.getScopeId()));

        //
        // Build list
        CertificateListResult result = certificateFactory.newListResult();
        result.addItem(jwtCertificate);

        //
        // Return list
        return result;
    }

    @Override
    public long count(KapuaQuery query) throws KapuaException {
        //
        // Argument Validation
        ArgumentValidator.notNull(query, "query");

        //
        // Check Access
        authorizationService.checkPermission(permissionFactory.newPermission(Domains.CERTIFICATE, Actions.read, query.getScopeId()));

        //
        // Return count
        return 1L;
    }

    @Override
    public Certificate update(Certificate entity) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void delete(KapuaId scopeId, KapuaId entityId) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Certificate generate(CertificateGenerator generator) {
        throw new UnsupportedOperationException();
    }

    @Override
    public byte[] sign(KapuaId scopeId, KapuaId certificateId, CertificateUsage intendedCertificateUsage, byte[] contentToSign) throws KapuaException {
        // Argument Validation
        ArgumentValidator.notNull(certificateId, "certificateId");
        ArgumentValidator.notNull(intendedCertificateUsage, "intendedCertificateUsage");
        ArgumentValidator.notNull(contentToSign, "contentToSign");

        // Check Access
        authorizationService.checkPermission(permissionFactory.newPermission(Domains.CERTIFICATE, Actions.execute, scopeId));

        //
        // Retrieve certificate
        Certificate signingCertificate = find(scopeId, certificateId);

        if (signingCertificate == null) {
            throw new KapuaEntityNotFoundException(Certificate.TYPE, certificateId);
        }

        if (!signingCertificate.getCertificateUsages().contains(intendedCertificateUsage)) {
            throw new KapuaCertificateException(KapuaCertificateErrorCodes.CERTIFICATE_NOT_FOR_USAGE, certificateId, intendedCertificateUsage);
        }

        //
        // Sign
        try {
           PrivateKey signingKey = CertificateUtils.stringToPrivateKey(signingCertificate.getPrivateKey(), signingCertificate.getPassword());

           Signature signatureBuilder = Signature.getInstance("SHA256withRSA");
           signatureBuilder.initSign(signingKey);
           signatureBuilder.update(contentToSign);

           return signatureBuilder.sign();
       } catch (Exception signException) {
           throw new KapuaCertificateException(KapuaCertificateErrorCodes.SIGNING_ERROR, signException.getMessage(), signException);
       }
    }

    @Override
    public KapuaTocd getConfigMetadata(KapuaId scopeId) {
        return emptyTocd;
    }

    @Override
    public Map<String, Object> getConfigValues(KapuaId scopeId) {
        return Collections.emptyMap();
    }

    @Override
    public void setConfigValues(KapuaId scopeId, KapuaId parentId, Map<String, Object> values) {
        throw new UnsupportedOperationException();
    }


    /**
     * Initialized the default JWT {@link Certificate}
     *
     * @return The initialized JWT {@link Certificate}
     * @throws KapuaCertificateException If {@link Certificate#getCertificate()} or {@link Certificate#getPrivateKey()} cannot be read
     * @since 2.1.0
     */
    private Certificate initDefaultJwtCertificate() throws KapuaCertificateException {
        CertificateUsage jwtCertificateUsage = new CertificateUsageImpl("JWT");
        Set<CertificateUsage> certificateUsages = Sets.newHashSet(jwtCertificateUsage);

        KeyUsageSetting keyUsageSetting = new KeyUsageSettingImpl();
        keyUsageSetting.setKeyUsage(KeyUsage.DIGITAL_SIGNATURE);
        keyUsageSetting.setAllowed(true);
        keyUsageSetting.setKapuaAllowed(true);

        Certificate certificate = new CertificateImpl(KapuaId.ONE);
        certificate.setId(KapuaId.ONE);
        certificate.setName("Default JWT Certificate");
        certificate.getKeyUsageSettings().add(keyUsageSetting);
        certificate.setCertificateUsages(certificateUsages);

        // Public Certificate
        String certificatePath = kapuaCertificateSetting.getString(KapuaCertificateSettingKeys.CERTIFICATE_JWT_CERTIFICATE);
        if (Strings.isNullOrEmpty(certificatePath)) {
            throw new KapuaCertificateException(KapuaCertificateErrorCodes.CERTIFICATE_ERROR, "Cannot initialize default JWT Certificate... Missing certificate path!");
        }
        try {
            certificate.setCertificate(CertificateUtils.readCertificateAsString(KapuaFileUtils.getAsFile(certificatePath)));
        } catch (Exception e) {
            throw new KapuaCertificateException(KapuaCertificateErrorCodes.CERTIFICATE_ERROR, "Cannot initialize default JWT Certificate... Error while reading certificate from path!", e);
        }

        // Private Key
        String privateKeyPath = kapuaCertificateSetting.getString(KapuaCertificateSettingKeys.CERTIFICATE_JWT_PRIVATE_KEY);
        if (Strings.isNullOrEmpty(privateKeyPath)) {
            throw new KapuaCertificateException(KapuaCertificateErrorCodes.CERTIFICATE_ERROR, "Cannot initialize default JWT Certificate... Missing private ket path!");
        }

        try {
            certificate.setPrivateKey(CertificateUtils.readPrivateKeyAsString(KapuaFileUtils.getAsFile(privateKeyPath)));
        } catch (Exception e) {
            throw new KapuaCertificateException(KapuaCertificateErrorCodes.CERTIFICATE_ERROR, "Cannot initialize default JWT Certificate... Error while reading private key from path!", e);
        }

        // Password
        certificate.setPassword(kapuaCertificateSetting.getString(KapuaCertificateSettingKeys.CERTIFICATE_JWT_PRIVATE_KEY_PASSWORD));

        //
        // Return init
        return certificate;
    }
}
