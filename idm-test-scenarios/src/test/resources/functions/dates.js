// Uses java.time, so it runs only as trusted code, on an approved library.
function startYear(prefix) {
  var year = java.time.LocalDate.now().getYear();
  return prefix + year;
}
