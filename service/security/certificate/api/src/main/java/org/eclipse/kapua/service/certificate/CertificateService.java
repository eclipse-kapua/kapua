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
package org.eclipse.kapua.service.certificate;

import org.eclipse.kapua.KapuaException;
import org.eclipse.kapua.model.id.KapuaId;
import org.eclipse.kapua.model.query.KapuaQuery;
import org.eclipse.kapua.service.KapuaEntityService;
import org.eclipse.kapua.service.KapuaNamedEntityService;
import org.eclipse.kapua.service.KapuaUpdatableEntityService;
import org.eclipse.kapua.service.config.KapuaConfigurableService;

import java.util.List;

/**
 * @since 1.0.0
 */
public interface CertificateService extends KapuaEntityService<Certificate, CertificateCreator>,
        KapuaNamedEntityService<Certificate>,
        KapuaUpdatableEntityService<Certificate>,
        KapuaConfigurableService {

    /**
     * @param scopeId
     * @param usage
     * @return
     * @throws KapuaException
     * @deprecated Since 2.0.0 Use the query method with CertificateQuery.setIncludeInherited(true) instead
     */
    @Deprecated
    List<Certificate> findAncestorsCertificates(KapuaId scopeId, CertificateUsage usage) throws KapuaException;

    @Override
    CertificateListResult query(KapuaQuery query) throws KapuaException;

    Certificate generate(CertificateGenerator generator) throws KapuaException;

    /**
     * Signs the given content with the given {@link Certificate#getPrivateKey()}
     *
     * @param scopeId  The {@link Certificate#getScopeId()}
     * @param certificateId The {@link Certificate#getId()}
     * @param intendedCertificateUsage The intended {@link Certificate#getCertificateUsages()} for the signed content
     * @param contentToSign The content to sign
     * @return The signature for the given content
     * @throws KapuaException
     * @since 2.1.0
     */
    byte[] sign(KapuaId scopeId, KapuaId certificateId, CertificateUsage intendedCertificateUsage, byte[] contentToSign) throws KapuaException;
}
