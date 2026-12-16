// Pure helpers: no Java, so they run without an approval.
function loginName(first, last) {
  return (first.charAt(0) + last).toLowerCase();
}

function fullName(first, last) {
  return first + ' ' + last;
}
