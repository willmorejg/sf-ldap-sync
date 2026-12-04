#!/bin/sh
# Adds the people's mailing address to a server built before 2026-12-04:
#   - schema: acmeAddressLine2, allowed on acmeUser, as in 01-acmeinsurance-schema.ldif
#     (street, l, st and postalCode are standard inetOrgPerson attributes)
#   - constraints under ou=people: postalCode is a ZIP code (12345 or 12345-6789), and
#     street, l, st and postalCode hold one value each, as in 10-config-db.ldif
#
# Run inside the openldap container (needs ldapi:/// as root for cn=config):
#   podman cp openldap/migrations/2026-12-04-add-mailing-address.sh sf-ldap-sync_openldap_1:/tmp/m.sh
#   podman exec sf-ldap-sync_openldap_1 sh /tmp/m.sh
# Safe to run twice: each step checks whether it is already done.
set -eu
B=dc=acmeinsurance,dc=com
PEOPLE="ldap:///ou=people,$B??sub"
CFG="-Q -Y EXTERNAL -H ldapi:///"
DB="olcDatabase={1}mdb,cn=config"
OID_ATTR=1.3.6.1.4.1.99999.1.1.15
OID_USER=1.3.6.1.4.1.99999.1.2.1

values() { # values <dn> <attr>: every value, one per line, unwrapped
  ldapsearch $CFG -b "$1" -s base -LLL -o ldif-wrap=no "$2" | grep "^$2:" || true
}

# 1. Schema. The attribute must exist before a class can name it.
SCHEMA=$(ldapsearch $CFG -b cn=schema,cn=config -s one -LLL '(cn=*acmeinsurance)' 1.1 | sed -n 's/^dn: //p')
[ -n "$SCHEMA" ] || { echo "cn=acmeinsurance schema not found"; exit 1; }
if values "$SCHEMA" olcAttributeTypes | grep -q "$OID_ATTR "; then
  echo "schema: acmeAddressLine2 already defined"
else
  ldapmodify $CFG >/dev/null <<L
dn: $SCHEMA
changetype: modify
add: olcAttributeTypes
olcAttributeTypes: ( $OID_ATTR NAME 'acmeAddressLine2' DESC 'Second line of the mailing address (street holds the first)' EQUALITY caseIgnoreMatch SUBSTR caseIgnoreSubstringsMatch SYNTAX 1.3.6.1.4.1.1466.115.121.1.15{128} SINGLE-VALUE )
L
  echo "schema: added acmeAddressLine2"
fi
if values "$SCHEMA" olcObjectClasses | grep "$OID_USER " | grep -q acmeAddressLine2; then
  echo "schema: acmeUser already allows acmeAddressLine2"
else
  # Replace every class value, in order, with acmeUser extended.
  tmp=$(mktemp)
  {
    echo "dn: $SCHEMA"
    echo "changetype: modify"
    echo "replace: olcObjectClasses"
    values "$SCHEMA" olcObjectClasses \
      | sed "/$OID_USER /s/MUST acmeUserType *)\$/MUST acmeUserType MAY acmeAddressLine2 )/"
  } > "$tmp"
  grep "$OID_USER " "$tmp" | grep -q acmeAddressLine2 \
    || { echo "could not rewrite acmeUser; see $tmp"; exit 1; }
  ldapmodify $CFG -f "$tmp" >/dev/null
  rm -f "$tmp"
  echo "schema: acmeUser now allows acmeAddressLine2"
fi

# 2. Constraints, each added unless a value for that attribute and rule is there.
CONSTRAINT=$(ldapsearch $CFG -b "$DB" -s one -LLL '(objectClass=olcConstraintConfig)' 1.1 | sed -n 's/^dn: //p')
[ -n "$CONSTRAINT" ] || { echo "no constraint overlay on $DB" >&2; exit 1; }
constrain() { # constrain <attr> <type> <value...>
  attr=$1; type=$2; shift 2
  if values "$CONSTRAINT" olcConstraintAttribute | grep -q "^olcConstraintAttribute: $attr $type "; then
    echo "constraint: $attr $type already present"
  else
    printf 'dn: %s\nchangetype: modify\nadd: olcConstraintAttribute\nolcConstraintAttribute: %s %s %s restrict=%s\n' \
      "$CONSTRAINT" "$attr" "$type" "$*" "$PEOPLE" | ldapmodify $CFG >/dev/null
    echo "constraint: added $attr $type"
  fi
}
constrain postalCode regex '"^[0-9]{5}(-[0-9]{4})?$"'
for a in street l st postalCode; do
  constrain "$a" count 1
done
