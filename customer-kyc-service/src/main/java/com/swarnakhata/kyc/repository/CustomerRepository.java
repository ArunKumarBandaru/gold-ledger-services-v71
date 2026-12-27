package com.swarnakhata.kyc.repository;

import com.swarnakhata.kyc.entity.Customer;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface CustomerRepository extends JpaRepository<Customer, Long> {
    List<Customer> findAllByOrderByCustomerIdDesc();
    /** Customer names are unique (ignoring upper/lower case), so this finds the one customer with that name, if any. */
    List<Customer> findByNameIgnoreCase(String name);

    List<Customer> findByAadhaarNumberOrderByCustomerIdDesc(String aadhaarNumber);
    List<Customer> findByNameContainingIgnoreCaseOrderByCustomerIdDesc(String name);
}
