MERGE (employee:Employee {employeeId: $employeeId})
SET employee.name = $name,
    employee.careerYears = $careerYears
