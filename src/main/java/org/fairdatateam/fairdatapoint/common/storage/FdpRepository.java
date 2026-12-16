/**
 * The MIT License
 * Copyright © 2017 FAIR Data Team
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 */
package org.fairdatateam.fairdatapoint.common.storage;

import org.springframework.data.repository.ListCrudRepository;
import org.springframework.data.repository.ListPagingAndSortingRepository;
import org.springframework.data.repository.NoRepositoryBean;

import java.util.List;

/**
 * Base interface for the FDP's application-data repositories (fork-only). Replaces Spring Data's
 * {@code MongoRepository} with only generic Spring Data interfaces, so the same repository interfaces (and their
 * derived query methods) can be implemented by a storage module other than MongoDB.
 *
 * <p>{@code insert} is kept as a plain alias of {@code save} because upstream code and tests call it.</p>
 *
 * @param <T>  the document type
 * @param <I> the id type
 */
@NoRepositoryBean
public interface FdpRepository<T, I> extends ListCrudRepository<T, I>, ListPagingAndSortingRepository<T, I> {

    /**
     * Same as {@link #save(Object)} (MongoDB-compatible name).
     */
    default <S extends T> S insert(S entity) {
        return save(entity);
    }

    /**
     * Same as {@link #saveAll(Iterable)} (MongoDB-compatible name).
     */
    default <S extends T> List<S> insert(Iterable<S> entities) {
        return saveAll(entities);
    }
}
